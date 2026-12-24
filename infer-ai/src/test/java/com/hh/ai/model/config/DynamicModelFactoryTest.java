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
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DynamicModelFactoryTest {

    private final DynamicModelFactory factory = new DynamicModelFactory();

    @Test
    void buildsOpenAiChatModelWithConfiguredEndpointAndModelName() {
        ModelConfigDO config = ModelConfigDO.builder()
                .provider("openai")
                .apiKey("sk-test")
                .endpointUrl("https://example.com/v1")
                .modelName("gpt-test")
                .build();

        OpenAIChatModel model = factory.createChatModel(config);

        assertThat(model).isNotNull();
        assertThat(model.getModelName()).isEqualTo("gpt-test");
    }

    @Test
    void customProviderAllowsBlankApiKeyWhileOpenAiProviderRequiresIt() {
        ModelConfigDO custom = ModelConfigDO.builder()
                .provider("custom")
                .apiKey("")
                .endpointUrl("http://127.0.0.1:8000/v1")
                .modelName("local-model")
                .build();
        assertThat(factory.createChatModel(custom)).isNotNull();

        ModelConfigDO missingKey = ModelConfigDO.builder()
                .provider("openai")
                .apiKey(" ")
                .endpointUrl("https://example.com/v1")
                .modelName("gpt-test")
                .build();
        assertThatThrownBy(() -> factory.createChatModel(missingKey))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("apiKey must not be empty");
    }

    @Test
    void validatesRequiredEndpointAndModelName() {
        assertThatThrownBy(() -> factory.createChatModel(ModelConfigDO.builder()
                .provider("custom")
                .modelName("gpt-test")
                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("baseUrl must not be empty");
        assertThatThrownBy(() -> factory.createChatModel(ModelConfigDO.builder()
                .provider("custom")
                .endpointUrl("http://127.0.0.1:8000/v1")
                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("modelName must not be empty");
    }
}
