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
package com.hh.ai.model.controller.request;

import lombok.Data;

/**
 * 模型配置更新请求（所有字段可选）
 */
@Data
public class ModelConfigUpdateRequest {

    /**
     * 配置名称
     */
    private String name;

    /**
     * 模型提供商（如 openai / ollama）
     */
    private String provider;

    /**
     * API 密钥
     */
    private String apiKey;

    /**
     * 端点 URL
     */
    private String endpointUrl;

    /**
     * 模型名称
     */
    private String modelName;

    private Boolean supportsVision;
}
