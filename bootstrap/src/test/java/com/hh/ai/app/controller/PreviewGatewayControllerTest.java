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
package com.hh.ai.app.controller;

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.service.PreviewGatewayTargetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PreviewGatewayControllerTest {

    private static final String TOKEN = "shared-gateway-token";

    private AppProperties properties;
    private PreviewGatewayTargetService targetService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        properties = new AppProperties();
        properties.setPreviewGatewayToken(TOKEN);
        targetService = mock(PreviewGatewayTargetService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new PreviewGatewayController(properties, targetService))
                .build();
    }

    @Test
    void returnsPreviewTargetForLoopbackRequestWithValidToken() throws Exception {
        when(targetService.resolve("app-1")).thenReturn(new PreviewGatewayTargetService.Target(
                "app-1", 20001, "RUNNING", "app"));

        mockMvc.perform(get("/internal/preview-target/app-1")
                        .header("X-HH-Preview-Gateway-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.appId").value("app-1"))
                .andExpect(jsonPath("$.hostPort").value(20001))
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.kind").value("app"));
    }

    @Test
    void templatePreviewTargetIsReturnedAsWell() throws Exception {
        when(targetService.resolve("tpl-1")).thenReturn(new PreviewGatewayTargetService.Target(
                "tpl-1", 20999, "RUNNING", "template-preview"));

        mockMvc.perform(get("/internal/preview-target/tpl-1")
                        .header("X-HH-Preview-Gateway-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("template-preview"))
                .andExpect(jsonPath("$.hostPort").value(20999));
    }

    @Test
    void rejectsMissingOrWrongTokenAndUnconfiguredToken() throws Exception {
        mockMvc.perform(get("/internal/preview-target/app-1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        mockMvc.perform(get("/internal/preview-target/app-1")
                        .header("X-HH-Preview-Gateway-Token", "wrong-token"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(targetService);

        properties.setPreviewGatewayToken("");
        mockMvc.perform(get("/internal/preview-target/app-1")
                        .header("X-HH-Preview-Gateway-Token", ""))
                .andExpect(status().isForbidden());
        verifyNoInteractions(targetService);
    }

    @Test
    void rejectsNonLoopbackCallerEvenWithValidToken() throws Exception {
        mockMvc.perform(get("/internal/preview-target/app-1")
                        .header("X-HH-Preview-Gateway-Token", TOKEN)
                        .with(request -> {
                            request.setRemoteAddr("203.0.113.10");
                            return request;
                        }))
                .andExpect(status().isForbidden());
        verifyNoInteractions(targetService);
    }

    @Test
    void returns404WhenTargetIsMissing() throws Exception {
        mockMvc.perform(get("/internal/preview-target/missing-app")
                        .header("X-HH-Preview-Gateway-Token", TOKEN))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));
    }

    @Test
    void stoppedTargetKeepsNullPortInResponse() throws Exception {
        when(targetService.resolve("app-2")).thenReturn(new PreviewGatewayTargetService.Target(
                "app-2", null, "STOPPED", "app"));

        MvcResult result = mockMvc.perform(get("/internal/preview-target/app-2")
                        .header("X-HH-Preview-Gateway-Token", TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("STOPPED"))
                .andExpect(jsonPath("$.hostPort").doesNotExist())
                .andReturn();

        assertThat(result.getResponse().getContentAsString()).contains("\"hostPort\":null");
    }

    @Test
    void listenerIsCalledWithTokenHeaderMissingOrPresent() throws Exception {
        properties.setPreviewGatewayToken(TOKEN);
        when(targetService.resolve("app-1")).thenReturn(new PreviewGatewayTargetService.Target(
                "app-1", 20001, "RUNNING", "app"));

        mockMvc.perform(get("/internal/preview-target/app-1")
                        .header("X-HH-Preview-Gateway-Token", " " + TOKEN + " "))
                .andExpect(status().isOk());
    }
}
