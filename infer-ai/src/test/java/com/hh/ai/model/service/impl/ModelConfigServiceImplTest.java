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
package com.hh.ai.model.service.impl;

import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModelConfigServiceImplTest {

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void enableMarksTargetAndDisablesOtherModelsForCurrentUser() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ModelConfigMapper mapper = mock(ModelConfigMapper.class);
        DynamicModelFactory modelFactory = mock(DynamicModelFactory.class);
        when(mapper.selectOne(any())).thenReturn(ModelConfigDO.builder()
                .id("model-2")
                .userId("user-1")
                .deleted(0)
                .build());
        ModelConfigServiceImpl service = new ModelConfigServiceImpl(mapper, modelFactory);

        service.enable("model-2");

        ArgumentCaptor<ModelConfigDO> captor = ArgumentCaptor.forClass(ModelConfigDO.class);
        verify(mapper, times(1)).update(any(), any());
        verify(mapper).updateById(captor.capture());
        assertThat(captor.getValue().getEnabled()).isEqualTo(1);
    }

    @Test
    void listByUserReturnsEnabledFlag() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ModelConfigMapper mapper = mock(ModelConfigMapper.class);
        DynamicModelFactory modelFactory = mock(DynamicModelFactory.class);
        when(mapper.selectList(any())).thenReturn(List.of(ModelConfigDO.builder()
                .id("model-1")
                .userId("user-1")
                .name("Default")
                .provider("openai")
                .endpointUrl("https://api.openai.com")
                .modelName("gpt-4.1")
                .enabled(1)
                .deleted(0)
                .build()));
        ModelConfigServiceImpl service = new ModelConfigServiceImpl(mapper, modelFactory);

        assertThat(service.listByUser())
                .singleElement()
                .extracting(ModelConfigVO::getEnabled)
                .isEqualTo(true);
    }

    @Test
    void createAndUpdatePersistSupportsVisionFlag() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        ModelConfigMapper mapper = mock(ModelConfigMapper.class);
        DynamicModelFactory modelFactory = mock(DynamicModelFactory.class);
        when(mapper.selectOne(any())).thenReturn(null);
        ModelConfigServiceImpl service = new ModelConfigServiceImpl(mapper, modelFactory);

        ModelConfigCreateRequest create = new ModelConfigCreateRequest();
        create.setName("Vision");
        create.setProvider("openai");
        create.setApiKey("key");
        create.setEndpointUrl("https://api.openai.com");
        create.setModelName("gpt-4o");
        create.setSupportsVision(true);
        service.create(create);

        ArgumentCaptor<ModelConfigDO> created = ArgumentCaptor.forClass(ModelConfigDO.class);
        verify(mapper).insert(created.capture());
        assertThat(created.getValue().getSupportsVision()).isEqualTo(1);

        ModelConfigDO existing = ModelConfigDO.builder()
                .id("model-1").userId("user-1").name("Vision").supportsVision(1).deleted(0).build();
        when(mapper.selectOne(any())).thenReturn(existing);
        ModelConfigUpdateRequest update = new ModelConfigUpdateRequest();
        update.setSupportsVision(false);
        service.update("model-1", update);

        ArgumentCaptor<ModelConfigDO> updated = ArgumentCaptor.forClass(ModelConfigDO.class);
        verify(mapper).updateById(updated.capture());
        assertThat(updated.getValue().getSupportsVision()).isZero();
    }

    @Test
    void testCallsOpenAiCompatibleEndpointThroughDynamicModelFactoryAndReActAgent() throws Exception {
        String sse = "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                + "\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"role\":\"assistant\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                + "\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                + "\"delta\":{\"content\":\"4\"},\"finish_reason\":null}]}\n\n"
                + "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,"
                + "\"model\":\"test-model\",\"choices\":[{\"index\":0,"
                + "\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
                + "data: [DONE]\n\n";
        AtomicReference<String> requestBody = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = sse.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/event-stream");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(bytes);
            }
        });
        server.start();
        try {
            UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
            ModelConfigMapper mapper = mock(ModelConfigMapper.class);
            ModelConfigDO config = ModelConfigDO.builder()
                    .id("model-1")
                    .userId("user-1")
                    .name("Local OpenAI")
                    .provider("openai")
                    .apiKey("test-api-key")
                    .endpointUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                    .modelName("test-model")
                    .enabled(1)
                    .deleted(0)
                    .build();
            when(mapper.selectOne(any())).thenReturn(config);
            ModelConfigServiceImpl service = new ModelConfigServiceImpl(mapper, new DynamicModelFactory());
            ModelConfigTestRequest request = new ModelConfigTestRequest();
            request.setId("model-1");

            assertThat(service.test(request)).containsExactly("4");
            assertThat(requestBody.get())
                    .contains("\"model\":\"test-model\"")
                    .contains("\"stream\":true");
        } finally {
            server.stop(0);
        }
    }
}
