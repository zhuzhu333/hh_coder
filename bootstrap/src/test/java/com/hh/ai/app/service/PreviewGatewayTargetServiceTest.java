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
package com.hh.ai.app.service;

import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PreviewGatewayTargetServiceTest {

    private ChatRoomMapper chatRoomMapper;
    private AppPreviewMapper appPreviewMapper;
    private AppTemplateService templateService;
    private AppTemplatePreviewMapper templatePreviewMapper;
    private PreviewGatewayTargetService service;

    @BeforeEach
    void setUp() {
        chatRoomMapper = mock(ChatRoomMapper.class);
        appPreviewMapper = mock(AppPreviewMapper.class);
        templateService = mock(AppTemplateService.class);
        templatePreviewMapper = mock(AppTemplatePreviewMapper.class);
        service = new PreviewGatewayTargetService(chatRoomMapper, appPreviewMapper, templateService,
                templatePreviewMapper);
    }

    @Test
    void resolvesAppPreviewPortStatusAndKind() {
        when(chatRoomMapper.selectById("app-1")).thenReturn(ChatRoomDO.builder()
                .id("app-1").roomType(AppConstants.ROOM_TYPE_APP).build());
        when(appPreviewMapper.selectById("app-1")).thenReturn(AppPreviewDO.builder()
                .roomId("app-1").hostPort(20001).status(AppConstants.PREVIEW_STATUS_RUNNING).build());

        PreviewGatewayTargetService.Target target = service.resolve("  app-1  ");

        assertThat(target).isNotNull();
        assertThat(target.id()).isEqualTo("app-1");
        assertThat(target.hostPort()).isEqualTo(20001);
        assertThat(target.status()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(target.kind()).isEqualTo(AppConstants.APP_KIND);
        verifyNoInteractions(templateService, templatePreviewMapper);
    }

    @Test
    void appWithoutPreviewRowIsStoppedWithNoPort() {
        when(chatRoomMapper.selectById("app-1")).thenReturn(ChatRoomDO.builder()
                .id("app-1").roomType(AppConstants.ROOM_TYPE_APP).build());

        PreviewGatewayTargetService.Target target = service.resolve("app-1");

        assertThat(target).isNotNull();
        assertThat(target.hostPort()).isNull();
        assertThat(target.status()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(target.kind()).isEqualTo(AppConstants.APP_KIND);
    }

    @Test
    void resolvesTemplatePreviewWhenNoAppRoomExists() {
        when(chatRoomMapper.selectById("tpl-1")).thenReturn(null);
        when(templateService.findTemplate("tpl-1")).thenReturn(AppTemplateDO.builder().id("tpl-1").build());
        when(templatePreviewMapper.selectById("tpl-1")).thenReturn(AppTemplatePreviewDO.builder()
                .templateId("tpl-1").hostPort(20999).status(AppConstants.PREVIEW_STATUS_RUNNING).build());

        PreviewGatewayTargetService.Target target = service.resolve("tpl-1");

        assertThat(target).isNotNull();
        assertThat(target.id()).isEqualTo("tpl-1");
        assertThat(target.hostPort()).isEqualTo(20999);
        assertThat(target.status()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(target.kind()).isEqualTo(AppConstants.TEMPLATE_PREVIEW_KIND);
    }

    @Test
    void nonAppRoomIsNotTreatedAsApplicationAndDeletedOrMissingIdReturnsNull() {
        when(chatRoomMapper.selectById("room-1")).thenReturn(ChatRoomDO.builder()
                .id("room-1").roomType(AppConstants.ROOM_TYPE_CHAT).build());

        assertThat(service.resolve("room-1")).isNull();
        assertThat(service.resolve("missing-app")).isNull();
        verify(appPreviewMapper, never()).selectById("room-1");
        verify(appPreviewMapper, never()).selectById("missing-app");
    }

    @Test
    void templateWithoutPreviewRowIsStoppedWithNoPort() {
        when(chatRoomMapper.selectById("tpl-2")).thenReturn(null);
        when(templateService.findTemplate("tpl-2")).thenReturn(AppTemplateDO.builder().id("tpl-2").build());

        PreviewGatewayTargetService.Target target = service.resolve("tpl-2");

        assertThat(target).isNotNull();
        assertThat(target.hostPort()).isNull();
        assertThat(target.status()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "../x", "a.b", "a/b", "a b", "-lead"})
    void invalidIdsAreRejectedWithoutTouchingStorage(String id) {
        assertThat(service.resolve(id)).isNull();
        verifyNoInteractions(chatRoomMapper, appPreviewMapper, templateService, templatePreviewMapper);
    }

    @Test
    void overlyLongIdsAreRejectedWithoutTouchingStorage() {
        assertThat(service.resolve("a".repeat(65))).isNull();
        String maxId = "a".repeat(64);
        assertThat(service.resolve(maxId)).isNull();
        verify(chatRoomMapper).selectById(maxId);
    }
}
