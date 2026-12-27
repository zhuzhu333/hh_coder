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

import com.hh.ai.app.controller.request.CreateAppTemplateRequest;
import com.hh.ai.app.controller.vo.AppTemplatePreviewVO;
import com.hh.ai.app.controller.vo.AppTemplateVO;
import com.hh.ai.app.service.AppService;
import com.hh.ai.app.service.AppTemplatePreviewService;
import com.hh.ai.app.service.AppTemplateService;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.errorcode.BaseErrorCode;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/**
 * Application template endpoints: list saved templates, save an application's active version
 * as a template (capturing its homepage as the card thumbnail), serve the thumbnail and back
 * the template experience page ({@code GET /app-templates/{id}} and
 * {@code GET /app-templates/{id}/preview}).
 */
@RestController
@RequiredArgsConstructor
public class AppTemplateController {

    private final AppService appService;
    private final AppTemplateService templateService;
    private final AppTemplatePreviewService previewService;

    @GetMapping("/app-templates")
    public Result<List<AppTemplateVO>> list() {
        return Results.success(templateService.listTemplates());
    }

    @GetMapping("/app-templates/{templateId}")
    public Result<AppTemplateVO> detail(@PathVariable String templateId) {
        return Results.success(templateService.getTemplate(templateId));
    }

    /**
     * Ensures (default {@code refresh=true}) or observes ({@code refresh=false}) the shared
     * preview of a template. The result changes with the preview lifecycle, so the response
     * must never be cached: {@code Cache-Control: no-store} is set on both the success body
     * and the business-error body (which keeps the existing HTTP 200 + non-zero code
     * contract instead of falling through to the generic handler).
     */
    @GetMapping("/app-templates/{templateId}/preview")
    public ResponseEntity<Result<AppTemplatePreviewVO>> preview(
            @PathVariable String templateId,
            @RequestParam(name = "refresh", defaultValue = "true") boolean refresh) {
        Result<AppTemplatePreviewVO> body;
        try {
            AppTemplatePreviewVO preview = refresh
                    ? previewService.ensureTemplatePreview(templateId)
                    : previewService.viewTemplatePreview(templateId);
            body = Results.success(preview);
        } catch (AbstractException ex) {
            // Same code/message fallback as Results.failure(AbstractException), so business errors
            // keep the exact HTTP 200 + non-zero code contract while still carrying no-store.
            body = new Result<AppTemplatePreviewVO>()
                    .setCode(Optional.ofNullable(ex.getErrorCode()).orElse(BaseErrorCode.SERVICE_ERROR.code()))
                    .setMessage(Optional.ofNullable(ex.getErrorMessage()).orElse(BaseErrorCode.SERVICE_ERROR.message()));
        }
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    @PostMapping("/apps/{appId}/templates")
    public Result<AppTemplateVO> create(@PathVariable String appId,
                                        @RequestBody(required = false) CreateAppTemplateRequest request) {
        ChatRoomDO room = appService.requireOwnedApp(appId);
        return Results.success(templateService.createFromApp(room, request == null ? null : request.getName()));
    }

    @GetMapping("/app-templates/{templateId}/thumbnail")
    public ResponseEntity<Resource> thumbnail(@PathVariable String templateId) {
        Path file = templateService.thumbnailPathForCurrentUser(templateId);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .body(new FileSystemResource(file));
    }
}
