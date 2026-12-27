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

import com.hh.ai.app.controller.request.UpdateConversationCapabilitiesRequest;
import com.hh.ai.app.controller.vo.AppConversationVO;
import com.hh.ai.app.service.AppService;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Application build conversation endpoints: list / create-and-activate / switch / mounted
 * capabilities.
 */
@RestController
@RequiredArgsConstructor
public class AppConversationController {

    private final AppService appService;

    @GetMapping("/apps/{appId}/conversations")
    public Result<List<AppConversationVO>> list(@PathVariable String appId) {
        return Results.success(appService.listConversations(appId));
    }

    @PostMapping("/apps/{appId}/conversations")
    public Result<List<AppConversationVO>> create(@PathVariable String appId) {
        return Results.success(appService.createConversation(appId));
    }

    @PostMapping("/apps/{appId}/conversations/{conversationId}/activate")
    public Result<List<AppConversationVO>> activate(@PathVariable String appId,
                                                    @PathVariable String conversationId) {
        return Results.success(appService.activateConversation(appId, conversationId));
    }

    /**
     * Permanently deletes a non-default conversation (messages, attachments, mounted capabilities
     * and Agent session state). Returns the refreshed conversation list.
     */
    @DeleteMapping("/apps/{appId}/conversations/{conversationId}")
    public Result<List<AppConversationVO>> delete(@PathVariable String appId,
                                                  @PathVariable String conversationId) {
        return Results.success(appService.deleteConversation(appId, conversationId));
    }

    /**
     * Replaces the Skill / MCP mounts remembered by one conversation. Returns the refreshed
     * conversation list (same shape as create/activate). Allowed while a run is active.
     */
    @PutMapping("/apps/{appId}/conversations/{conversationId}/capabilities")
    public Result<List<AppConversationVO>> updateCapabilities(
            @PathVariable String appId,
            @PathVariable String conversationId,
            @RequestBody(required = false) UpdateConversationCapabilitiesRequest request) {
        return Results.success(appService.updateConversationCapabilities(appId, conversationId, request));
    }
}
