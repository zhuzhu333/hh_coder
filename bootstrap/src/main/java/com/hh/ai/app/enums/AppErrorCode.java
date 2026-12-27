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
package com.hh.ai.app.enums;

import com.hh.ai.framework.errorcode.IErrorCode;

/**
 * App Studio client/service error codes.
 *
 * <p>A02xxxx are user-facing client errors (busy/conflict/not found/missing config),
 * B02xxxx are service-side failures of the application runtime/version pipeline.
 */
public enum AppErrorCode implements IErrorCode {

    APP_RUN_BUSY("A020001", "应用正在构建中，请等待当前运行结束或先停止"),
    APP_SWITCH_BUSY("A020002", "应用正在切换版本，请稍后重试"),
    APP_DEFAULT_MODEL_MISSING("A020003", "请先在模型配置中启用默认模型"),
    APP_NOT_FOUND("A020004", "应用不存在或无权访问"),
    APP_VERSION_NOT_FOUND("A020005", "应用版本不存在"),
    APP_RUN_NOT_FOUND("A020006", "应用运行记录不存在"),
    APP_RUN_ALREADY_FINISHED("A020007", "运行已结束"),
    APP_INVALID_REQUEST("A020008", "请求参数不合法"),
    APP_TEMPLATE_NOT_SUPPORTED("A020009", "不支持的模板"),
    APP_TEMPLATE_SOURCE_EMPTY("A020010", "应用暂无可用版本，无法添加到应用模板"),
    APP_TEMPLATE_NOT_FOUND("A020011", "应用模板不存在或无权访问"),
    APP_TEMPLATE_UNAVAILABLE("A020012", "模板暂不可用：模板快照缺失或已损坏"),
    APP_TEMPLATE_PREVIEW_LIMIT("A020013", "模板预览资源已达上限，请稍后重试"),
    APP_VERSION_ACTIVE_UNDELETABLE("A020014", "当前激活版本不可删除，请先切换到其他版本"),
    APP_CONVERSATION_NOT_FOUND("A020015", "会话不存在"),
    APP_SKILL_UNAVAILABLE("A020016", "所选 Skill 不存在、已停用或无权访问"),
    APP_MCP_UNAVAILABLE("A020017", "所选 MCP 配置不存在、已停用或无权访问"),
    APP_ATTACHMENT_UNAVAILABLE("A020018", "所选图片不存在或已失效，请重新上传"),
    APP_VISION_MODEL_REQUIRED("A020019", "当前默认模型不支持图片输入，请先启用支持图片输入的模型或移除图片"),
    APP_CONVERSATION_DEFAULT_UNDELETABLE("A020020", "默认会话不可删除"),

    APP_RUNTIME_UNAVAILABLE("B020001", "应用运行时不可用"),
    APP_VERIFICATION_FAILED("B020002", "应用验证未通过"),
    APP_SNAPSHOT_FAILED("B020003", "应用版本快照处理失败"),
    APP_VERSION_SWITCH_FAILED("B020004", "应用版本切换失败"),
    APP_INTERNAL_ERROR("B020005", "应用内部错误");

    private final String code;

    private final String message;

    AppErrorCode(String code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
