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
package com.hh.ai.workspace.controller;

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

@RestController
@RequiredArgsConstructor
public class WorkspaceController {

    private final WorkspaceService workspaceService;

    @GetMapping("/workspace/{chatRoomId}/files")
    public Result<List<WorkspaceFileVO>> list(@PathVariable String chatRoomId) {
        return Results.success(workspaceService.listFiles(chatRoomId));
    }

    @GetMapping("/workspace/{chatRoomId}/file")
    public Result<String> read(@PathVariable String chatRoomId, @RequestParam String path) {
        return Results.success(workspaceService.readTextFile(chatRoomId, path));
    }

    @GetMapping("/workspace/{chatRoomId}/download")
    public ResponseEntity<Resource> download(@PathVariable String chatRoomId, @RequestParam String path) {
        return ResponseEntity.ok(workspaceService.download(chatRoomId, path));
    }

    @PostMapping("/workspace/{chatRoomId}/notes")
    public Result<Void> note(@PathVariable String chatRoomId, @RequestBody FileNoteRequest request) {
        workspaceService.saveNote(chatRoomId, request);
        return Results.success();
    }
}
