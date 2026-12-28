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
package com.hh.ai.model.config;

import com.hh.ai.model.dao.entity.ModelConfigDO;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class DynamicModelFactory {
    /**
     * 统一使用 OpenAiChatModel，通过 baseUrl 实现多厂商兼容
     */
    public OpenAIChatModel createChatModel(ModelConfigDO config) {
        return createChatModel(config, false);
    }

    /**
     * Creates an OpenAI-compatible chat model. When {@code visionToolMedia} is true the
     * formatter moves media out of tool messages into a follow-up user message, because the
     * standard Chat Completions {@code tool} role only accepts text content.
     */
    public OpenAIChatModel createChatModel(ModelConfigDO config, boolean visionToolMedia) {
        return createChatModel(config, visionToolMedia, 2);
    }

    /**
     * Creates an OpenAI-compatible chat model with an upper bound on how many recent
     * tool-result images are kept in each formatted request (vision models).
     */
    public OpenAIChatModel createChatModel(ModelConfigDO config, boolean visionToolMedia, int maxToolImages) {
        log.info("Creating NEW ChatModel instance. Provider: {}, Model: {}, BaseUrl: {}", config.getProvider(),
                config.getModelName(), config.getEndpointUrl());
        // 1. 验证参数
        checkBasic(config);

        // 2. 构建 OpenAiApi (核心通讯对象)
        String apiKey = StringUtils.hasText(config.getApiKey()) ? config.getApiKey() : "";
        OpenAIChatModel model =
                OpenAIChatModel.builder()
                        .apiKey(apiKey)
                        .baseUrl(config.getEndpointUrl())
                        .modelName(config.getModelName())
                        .stream(true)
                        .formatter(visionToolMedia
                                ? new ToolImageChatFormatter(maxToolImages)
                                : new OpenAIChatFormatter())
                        .build();
        // 4. 返回统一的 OpenAiChatModel
        return model;
    }
    private static void checkBasic(ModelConfigDO config) {
        Assert.hasText(config.getEndpointUrl(), "baseUrl must not be empty");
        if (!"custom".equalsIgnoreCase(config.getProvider())) {
            Assert.hasText(config.getApiKey(), "apiKey must not be empty");
        }
        Assert.hasText(config.getModelName(), "modelName must not be empty");
    }
}
