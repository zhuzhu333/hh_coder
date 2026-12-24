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

/**
 * Persisted application run event types delivered over SSE.
 */
public enum AppEventType {

    RUN_STATUS("run_status"),
    TEXT_DELTA("text_delta"),
    TOOL_USE("tool_use"),
    TOOL_RESULT("tool_result"),
    VERIFY_RESULT("verify_result"),
    PREVIEW_STATUS("preview_status"),
    VERSION_CREATED("version_created"),
    ERROR("error"),
    RUN_FINISHED("run_finished");

    private final String code;

    AppEventType(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static AppEventType fromCode(String code) {
        for (AppEventType type : values()) {
            if (type.code.equals(code)) {
                return type;
            }
        }
        return null;
    }
}
