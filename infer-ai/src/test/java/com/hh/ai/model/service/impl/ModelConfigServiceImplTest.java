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
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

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
        verify(mapper, times(2)).update(any(), any());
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
}
