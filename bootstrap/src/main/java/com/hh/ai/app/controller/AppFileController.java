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

import com.hh.ai.app.service.AppService;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import com.hh.ai.workspace.controller.request.FileNoteRequest;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import com.hh.ai.workspace.service.WorkspaceService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Application-root scoped file access: tree, text read, download and notes.
 * Only files under {@code {workspace}/{userId}/{appId}/output} are reachable; internal
 * directories (node_modules/.vite/dist/.git/coverage) are hidden and path traversal is rejected.
 */
@RestController
@RequiredArgsConstructor
public class AppFileController {

    private final AppService appService;
    private final WorkspaceService workspaceService;

    @GetMapping("/apps/{appId}/files")
    public Result<List<WorkspaceFileVO>> files(@PathVariable String appId) {
        appService.requireOwnedApp(appId);
        return Results.success(workspaceService.listAppFiles(currentUserId(), appId));
    }

    @GetMapping("/apps/{appId}/file")
    public Result<String> file(@PathVariable String appId, @RequestParam String path) {
        appService.requireOwnedApp(appId);
        return Results.success(workspaceService.readAppTextFile(currentUserId(), appId, path));
    }

    @GetMapping("/apps/{appId}/download")
    public ResponseEntity<Resource> download(@PathVariable String appId, @RequestParam String path) {
        appService.requireOwnedApp(appId);
        return ResponseEntity.ok(workspaceService.downloadAppFile(currentUserId(), appId, path));
    }

    @PostMapping("/apps/{appId}/notes")
    public Result<Void> note(@PathVariable String appId, @RequestBody(required = false) FileNoteRequest request) {
        appService.requireOwnedApp(appId);
        if (request == null || request.getPath() == null || request.getPath().isBlank()) {
            throw new com.hh.ai.framework.exception.ClientException("文件路径不能为空");
        }
        workspaceService.saveAppNote(currentUserId(), appId, request.getPath(), request.getNote());
        return Results.success();
    }

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }
}
