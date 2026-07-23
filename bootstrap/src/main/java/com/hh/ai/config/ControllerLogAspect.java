/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hh.ai.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hh.ai.framework.context.UserContext;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.reactivestreams.Publisher;
import org.slf4j.MDC;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.multipart.MultipartFile;

import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Aspect
@Component
public class ControllerLogAspect {

    private static final int MAX_LOG_PAYLOAD_LENGTH = 2_000;
    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "password",
            "oldpassword",
            "newpassword",
            "confirmpassword",
            "apikey",
            "api_key",
            "token",
            "satoken",
            "authorization",
            "secret",
            "accesskey",
            "access_key");

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Around("within(com.hh.ai..controller..*)")
    public Object logControllerRequest(ProceedingJoinPoint joinPoint) throws Throwable {
        long startTime = System.currentTimeMillis();
        String traceId = traceId();
        MDC.put("traceId", traceId);
        HttpServletRequest request = currentRequest();
        String controllerMethod = controllerMethod(joinPoint);
        String requestSummary = sanitizeForLog(safeArgs(joinPoint.getArgs()));

        log.info(
                "Controller request start traceId={} method={} uri={} controller={} clientIp={} userId={} args={}",
                traceId,
                request == null ? "-" : request.getMethod(),
                request == null ? "-" : request.getRequestURI(),
                controllerMethod,
                request == null ? "-" : clientIp(request),
                currentUserId(),
                requestSummary);

        try {
            Object result = joinPoint.proceed();
            log.info(
                    "Controller request end traceId={} controller={} costMs={} result={}",
                    traceId,
                    controllerMethod,
                    System.currentTimeMillis() - startTime,
                    sanitizeForLog(safeReturnValue(result)));
            return result;
        } catch (Throwable ex) {
            log.error(
                    "Controller request error traceId={} controller={} costMs={} error={}",
                    traceId,
                    controllerMethod,
                    System.currentTimeMillis() - startTime,
                    ex.getMessage(),
                    ex);
            throw ex;
        } finally {
            MDC.remove("traceId");
        }
    }

    String sanitizeForLog(Object value) {
        Object safeValue = safeValue(value);
        String json = toJson(safeValue);
        return truncate(json);
    }

    private Object[] safeArgs(Object[] args) {
        if (args == null || args.length == 0) {
            return new Object[0];
        }
        return Arrays.stream(args)
                .filter(arg -> !shouldSkip(arg))
                .map(this::safeValue)
                .toArray();
    }

    private Object safeReturnValue(Object value) {
        if (value instanceof ResponseEntity<?> responseEntity) {
            Object body = responseEntity.getBody();
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("status", responseEntity.getStatusCode().value());
            summary.put("body", shouldSkip(body) ? skippedValue(body) : safeValue(body));
            return summary;
        }
        if (shouldSkip(value)) {
            return skippedValue(value);
        }
        return safeValue(value);
    }

    private Object safeValue(Object value) {
        if (value == null || shouldSkip(value)) {
            return value == null ? null : skippedValue(value);
        }
        try {
            JsonNode node = objectMapper.valueToTree(value);
            maskSensitiveFields(node);
            return node;
        } catch (IllegalArgumentException ex) {
            return String.valueOf(value);
        }
    }

    private void maskSensitiveFields(JsonNode node) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            ObjectNode objectNode = (ObjectNode) node;
            Iterator<Map.Entry<String, JsonNode>> fields = objectNode.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                if (isSensitiveKey(field.getKey())) {
                    objectNode.put(field.getKey(), "******");
                } else {
                    maskSensitiveFields(field.getValue());
                }
            }
            return;
        }
        if (node.isArray()) {
            node.forEach(this::maskSensitiveFields);
        }
    }

    private boolean isSensitiveKey(String key) {
        String normalized = key.replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
        return SENSITIVE_KEYS.contains(key.toLowerCase(Locale.ROOT)) || SENSITIVE_KEYS.contains(normalized);
    }

    private boolean shouldSkip(Object value) {
        return value instanceof ServletRequest
                || value instanceof ServletResponse
                || value instanceof MultipartFile
                || value instanceof Resource
                || value instanceof InputStream
                || value instanceof OutputStream
                || value instanceof Reader
                || value instanceof Writer
                || value instanceof Publisher<?>
                || value instanceof ServerSentEvent<?>;
    }

    private String skippedValue(Object value) {
        return value == null ? null : "[" + value.getClass().getSimpleName() + " skipped]";
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            return String.valueOf(value);
        }
    }

    private String truncate(String value) {
        if (value == null || value.length() <= MAX_LOG_PAYLOAD_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_LOG_PAYLOAD_LENGTH) + "...(truncated)";
    }

    private String traceId() {
        String existing = MDC.get("traceId");
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private HttpServletRequest currentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
            return attrs.getRequest();
        }
        return null;
    }

    private String clientIp(HttpServletRequest request) {
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp;
        }
        return request.getRemoteAddr();
    }

    private String currentUserId() {
        try {
            String userId = UserContext.getUserId();
            return userId == null ? "-" : userId;
        } catch (Exception ex) {
            return "-";
        }
    }

    private String controllerMethod(ProceedingJoinPoint joinPoint) {
        if (joinPoint.getSignature() instanceof MethodSignature signature) {
            Method method = signature.getMethod();
            return method.getDeclaringClass().getSimpleName() + "#" + method.getName();
        }
        return joinPoint.getSignature().toShortString();
    }
}
