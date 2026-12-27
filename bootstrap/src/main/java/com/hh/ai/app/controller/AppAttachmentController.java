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

import com.hh.ai.app.controller.vo.AppAttachmentVO;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.service.AppAttachmentService;
import com.hh.ai.app.service.AppService;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * Uploaded reference image attachments of an APP room (outside {@code output}, never in
 * snapshots/file tree): upload, raw image read and idempotent delete.
 *
 * <p>Every endpoint requires login and ownership of the app ({@code A020004} for foreign or
 * missing apps). The raw read supports the {@code satoken} query parameter through the global
 * Sa-Token configuration so an {@code <img>} tag can load it directly.
 */
@Slf4j
@RestController
@RequiredArgsConstructor
public class AppAttachmentController {

    private final AppService appService;
    private final AppAttachmentService attachmentService;

    @PostMapping("/apps/{appId}/attachments")
    public Result<AppAttachmentVO> upload(@PathVariable String appId,
                                          @RequestParam(value = "file", required = false) MultipartFile file) {
        ChatRoomDO room = appService.requireOwnedApp(appId);
        if (file == null) {
            throw new ClientException("请选择要上传的图片", AppErrorCode.APP_INVALID_REQUEST);
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException ex) {
            log.warn("Failed to read uploaded app attachment. appId={}", appId, ex);
            throw new ClientException("图片读取失败，请重试", AppErrorCode.APP_INVALID_REQUEST);
        }
        return Results.success(attachmentService.upload(room, file.getOriginalFilename(), content));
    }

    @GetMapping("/apps/{appId}/attachments/{attachmentId}")
    public ResponseEntity<byte[]> download(@PathVariable String appId, @PathVariable String attachmentId) {
        ChatRoomDO room = appService.requireOwnedApp(appId);
        AppAttachmentService.AttachmentContent content = attachmentService.read(room, attachmentId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.mimeType()))
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=3600")
                .header("X-Content-Type-Options", "nosniff")
                .contentLength(content.bytes().length)
                .body(content.bytes());
    }

    @DeleteMapping("/apps/{appId}/attachments/{attachmentId}")
    public Result<Void> delete(@PathVariable String appId, @PathVariable String attachmentId) {
        ChatRoomDO room = appService.requireOwnedApp(appId);
        attachmentService.delete(room, attachmentId);
        return Results.success();
    }

}
