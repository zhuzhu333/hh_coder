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
package com.hh.ai.app.controller;

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.service.PreviewGatewayTargetService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 本地预览网关专用的内部预览目标查询接口。
 *
 * <p>安全约束：</p>
 * <ul>
 *   <li>只接受来自回环地址（{@code 127.0.0.1}/{@code ::1}）的请求；</li>
 *   <li>请求头 {@code X-HH-Preview-Gateway-Token} 必须与
 *       {@code hh.app.preview-gateway-token} 常量时间相等；未配置令牌时一律拒绝；</li>
 *   <li>该路径在 {@code SaTokenConfig} 中对登录/用户上下文/演示模式拦截器放行，
 *       放行范围仅限 {@code /internal/preview-target/**}，不放行其他业务接口；</li>
 *   <li>响应只包含 {@code appId}/{@code hostPort}/{@code status}/{@code kind}，
 *       不包含路径、凭据或用户数据，且标记 {@code Cache-Control: no-store}。</li>
 * </ul>
 */
@RestController
@RequiredArgsConstructor
public class PreviewGatewayController {

    private static final String TOKEN_HEADER = "X-HH-Preview-Gateway-Token";

    private final AppProperties properties;
    private final PreviewGatewayTargetService targetService;

    @GetMapping("/internal/preview-target/{appId}")
    public ResponseEntity<Map<String, Object>> previewTarget(
            @PathVariable("appId") String appId,
            @RequestHeader(value = TOKEN_HEADER, required = false) String token,
            HttpServletRequest request) {
        if (!isLoopback(request.getRemoteAddr()) || !tokenMatches(token)) {
            return error(HttpStatus.FORBIDDEN, "forbidden");
        }
        PreviewGatewayTargetService.Target target = targetService.resolve(appId);
        if (target == null) {
            return error(HttpStatus.NOT_FOUND, "not_found");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("appId", target.id());
        body.put("hostPort", target.hostPort());
        body.put("status", target.status());
        body.put("kind", target.kind());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    private boolean tokenMatches(String provided) {
        String configured = properties.getPreviewGatewayToken() == null
                ? "" : properties.getPreviewGatewayToken().trim();
        if (configured.isEmpty() || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                configured.getBytes(StandardCharsets.UTF_8),
                provided.trim().getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isLoopback(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return false;
        }
        try {
            return InetAddress.getByName(remoteAddress.trim()).isLoopbackAddress();
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String code) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", code);
        return ResponseEntity.status(status)
                .cacheControl(CacheControl.noStore())
                .body(body);
    }
}
