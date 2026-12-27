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
package com.hh.ai.user.config;

import cn.dev33.satoken.exception.NotLoginException;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.errorcode.BaseErrorCode;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.web.Results;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

/**
 * 全局异常处理器
 *
 * <p>统一拦截 Controller 层抛出的异常，返回标准化的 Result 响应。
 * 对 AbstractException 子类提取其错误码和消息，对其他未预期异常返回通用的系统错误码。</p>
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 处理 AbstractException 及其子类异常
     *
     * @param ex 业务异常
     * @return 包含错误码和错误消息的标准响应
     */
    @ExceptionHandler(AbstractException.class)
    public Result<Void> handleAbstractException(AbstractException ex) {
        return Results.failure(ex);
    }

    /**
     * 未登录 / 登录态失效统一返回 HTTP 401，前端据此清理本地 token 并跳转登录页。
     *
     * <p>SSE 请求（{@code Accept: text/event-stream}）无法写出 JSON 结果，返回空体 401，
     * 让 EventSource 立即失败而不是返回一个无法解析的 JSON 响应。该处理不改变
     * {@code /chat-rooms/**}、{@code /apps/**} 等既有业务接口的 {@code Result} 约定。</p>
     */
    @ExceptionHandler(NotLoginException.class)
    public ResponseEntity<Object> handleNotLogin(NotLoginException ex, HttpServletRequest request) {
        String accept = request == null ? null : request.getHeader("Accept");
        if (accept != null && accept.contains("text/event-stream")) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new Result<Void>()
                        .setCode("A000401")
                        .setMessage("登录已失效，请重新登录"));
    }

    /**
     * 上传请求体超过 multipart 限制（默认 50MB）时由 Servlet 容器在进入 Controller 前抛出，
     * controller 级 {@code @ExceptionHandler} 捕获不到；这里统一映射为图片上传接口的
     * {@code A020008} 契约，避免落到通用 {@code B000001}。5MB 图片上限仍由
     * {@code AppAttachmentService} 校验并返回同样的错误码与文案。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public Result<Void> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        log.warn("Upload request exceeded multipart limit: {}", ex.getMessage());
        return Results.failure(new ClientException("单张图片不能超过 5MB。", AppErrorCode.APP_INVALID_REQUEST));
    }

    /** 非法/损坏的 multipart 请求统一按上传失败返回，不暴露容器细节。 */
    @ExceptionHandler(MultipartException.class)
    public Result<Void> handleMultipart(MultipartException ex) {
        log.warn("Malformed multipart request: {}", ex.getMessage());
        return Results.failure(new ClientException("图片上传失败，请重试", AppErrorCode.APP_INVALID_REQUEST));
    }

    /**
     * 处理未预期的其他异常
     *
     * @param ex 未预期异常
     * @return 包含通用系统错误码的标准响应
     */
    @ExceptionHandler(Exception.class)
    public Object handleException(Exception ex) {
        if (isClientAbort(ex)) {
            log.debug("Client aborted request: {}", ex.getMessage());
            return null;
        }
        log.error("Unexpected error", ex);
        return new Result<Void>()
                .setCode(BaseErrorCode.SERVICE_ERROR.code())
                .setMessage(BaseErrorCode.SERVICE_ERROR.message());
    }

    private boolean isClientAbort(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof ClientAbortException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
