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
 * Shared constants for the App Studio module.
 */
public final class AppConstants {

    public static final String ROOM_TYPE_CHAT = "CHAT";
    public static final String ROOM_TYPE_APP = "APP";

    public static final String AGENT_TYPE_CUSTOM = "CUSTOM";
    public static final String AGENT_TYPE_APP_BUILDER = "APP_BUILDER";
    public static final String BUILDER_AGENT_NAME = "应用构建师";
    public static final String BUILDER_AGENT_DESCRIPTION = "系统内置应用构建 Agent（由应用工坊自动管理）";

    public static final String PREVIEW_PROVIDER_DOCKER = "docker";
    public static final String PREVIEW_STATUS_STOPPED = "STOPPED";
    public static final String PREVIEW_STATUS_STARTING = "STARTING";
    public static final String PREVIEW_STATUS_RUNNING = "RUNNING";
    public static final String PREVIEW_STATUS_ERROR = "ERROR";

    public static final String SENDER_USER = "USER";
    public static final String SENDER_AGENT = "AGENT";

    public static final String OUTPUT_DIR = "output";
    public static final String ARTIFACTS_DIR = "artifacts";

    private AppConstants() {
    }
}
