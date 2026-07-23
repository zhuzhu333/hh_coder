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

import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.errorcode.BaseErrorCode;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.web.Results;
import lombok.extern.slf4j.Slf4j;
import org.apache.catalina.connector.ClientAbortException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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
