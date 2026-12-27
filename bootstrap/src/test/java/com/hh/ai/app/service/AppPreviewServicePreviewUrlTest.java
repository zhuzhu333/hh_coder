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

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.config.WorkspaceProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * 预览 URL 双模式：输出始终按当前配置动态计算，不依赖历史 {@code preview_url}，
 * 也不修改数据库记录。切换配置后已有预览行立即输出新地址。
 */
class AppPreviewServicePreviewUrlTest {

    @TempDir
    Path tempDir;

    private final AppProperties properties = new AppProperties();
    private AppPreviewService service;
    private AppPreviewDO row;

    @BeforeEach
    void setUp() {
        service = new AppPreviewService(
                mock(AppRuntimeClient.class),
                mock(AppPreviewMapper.class),
                mock(AppRunMapper.class),
                mock(ChatRoomMapper.class),
                new WorkspaceProperties(tempDir.toString()),
                properties,
                mock(AppEventService.class),
                mock(AppPreviewPortAllocator.class));
        row = AppPreviewDO.builder()
                .roomId("app-1")
                .hostPort(20001)
                .previewUrl("http://127.0.0.1:20001")
                .status(AppConstants.PREVIEW_STATUS_RUNNING)
                .build();
    }

    @Test
    void previewUrlFollowsCurrentModeForExistingRow() {
        assertThat(service.previewUrlFor(row)).isEqualTo("http://127.0.0.1:20001");
        assertThat(service.toVO(row, null).getUrl()).isEqualTo("http://127.0.0.1:20001");

        properties.setPreviewUrlTemplate("https://{appId}.demo.example.com");
        properties.setPreviewGatewayToken("shared-token");

        assertThat(service.previewUrlFor(row)).isEqualTo("https://app-1.demo.example.com");
        AppPreviewVO vo = service.toVO(row, null);
        assertThat(vo.getUrl()).isEqualTo("https://app-1.demo.example.com");
        assertThat(vo.getPort()).isEqualTo(20001);
        assertThat(vo.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.getPreviewUrl()).as("stored preview_url is never rewritten by reads")
                .isEqualTo("http://127.0.0.1:20001");

        properties.setPreviewUrlTemplate("");
        assertThat(service.toVO(row, null).getUrl()).as("switching back restores the local URL")
                .isEqualTo("http://127.0.0.1:20001");
    }

    @Test
    void missingPortFallsBackToStoredUrlAndNullRowYieldsNull() {
        AppPreviewDO noPort = AppPreviewDO.builder()
                .roomId("app-2")
                .previewUrl("http://127.0.0.1:20002")
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .build();

        properties.setPreviewUrlTemplate("https://{appId}.demo.example.com");
        properties.setPreviewGatewayToken("shared-token");

        assertThat(service.previewUrlFor(noPort)).isEqualTo("http://127.0.0.1:20002");
        assertThat(service.previewUrlFor(null)).isNull();
    }
}
