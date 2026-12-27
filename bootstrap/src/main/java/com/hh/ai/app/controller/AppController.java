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

import com.hh.ai.app.controller.request.CreateAppRequest;
import com.hh.ai.app.controller.request.UpdateAppRequest;
import com.hh.ai.app.controller.vo.AppDetailVO;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.controller.vo.AppSummaryVO;
import com.hh.ai.app.controller.vo.CreateAppVO;
import com.hh.ai.app.service.AppService;
import com.hh.ai.app.service.AppDeletionService;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * App Studio application endpoints: create/list/detail/messages and preview ensure.
 */
@RestController
@RequiredArgsConstructor
public class AppController {

    private final AppService appService;
    private final AppDeletionService deletionService;

    @PostMapping("/apps")
    public Result<CreateAppVO> create(@RequestBody(required = false) CreateAppRequest request) {
        return Results.success(appService.createApp(request));
    }

    @GetMapping("/apps")
    public Result<List<AppSummaryVO>> list() {
        return Results.success(appService.listApps());
    }

    @GetMapping("/apps/{appId}")
    public Result<AppDetailVO> detail(@PathVariable String appId) {
        return Results.success(appService.getAppDetail(appId));
    }

    @PatchMapping("/apps/{appId}")
    public Result<AppDetailVO> update(@PathVariable String appId,
                                     @RequestBody(required = false) UpdateAppRequest request) {
        return Results.success(appService.updateApp(appId, request));
    }

    @DeleteMapping("/apps/{appId}")
    public Result<Void> delete(@PathVariable String appId) {
        ChatRoomDO room = appService.requireOwnedApp(appId);
        deletionService.deleteApp(room);
        return Results.success();
    }

    @GetMapping("/apps/{appId}/messages")
    public Result<List<ChatMessageVO>> messages(@PathVariable String appId) {
        return Results.success(appService.listMessages(appId));
    }

    @GetMapping("/apps/{appId}/preview")
    public Result<AppPreviewVO> preview(@PathVariable String appId) {
        return Results.success(appService.ensurePreview(appId));
    }
}
