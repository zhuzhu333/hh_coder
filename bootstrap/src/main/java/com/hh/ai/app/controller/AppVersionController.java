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

import com.hh.ai.app.controller.vo.ActivateVersionVO;
import com.hh.ai.app.controller.vo.AppVersionVO;
import com.hh.ai.app.controller.vo.DeleteVersionVO;
import com.hh.ai.app.service.AppService;
import com.hh.ai.app.service.AppVersionDeletionService;
import com.hh.ai.app.service.AppVersionService;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Application version list, activation (rollback / switch) and deletion endpoints.
 */
@RestController
@RequiredArgsConstructor
public class AppVersionController {

    private final AppService appService;
    private final AppVersionService versionService;
    private final AppVersionDeletionService deletionService;

    @GetMapping("/apps/{appId}/versions")
    public Result<List<AppVersionVO>> list(@PathVariable String appId) {
        var room = appService.requireOwnedApp(appId);
        return Results.success(versionService.listVersions(room));
    }

    @PostMapping("/apps/{appId}/versions/{versionId}/activate")
    public Result<ActivateVersionVO> activate(@PathVariable String appId, @PathVariable String versionId) {
        return Results.success(appService.activateVersion(appId, versionId));
    }

    /**
     * Deletes a non-active version; remaining versions are renumbered to {@code 0..N-1} and
     * the still-active version id is kept. Ownership is verified before any deletion work.
     */
    @DeleteMapping("/apps/{appId}/versions/{versionId}")
    public Result<DeleteVersionVO> delete(@PathVariable String appId, @PathVariable String versionId) {
        var room = appService.requireOwnedApp(appId);
        return Results.success(deletionService.deleteVersion(room, versionId));
    }
}
