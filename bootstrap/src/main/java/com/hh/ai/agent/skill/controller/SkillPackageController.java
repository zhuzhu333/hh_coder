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
package com.hh.ai.agent.skill.controller;

import com.hh.ai.agent.skill.controller.request.SkillPackageImportRequest;
import com.hh.ai.agent.skill.controller.vo.SkillPackageVO;
import com.hh.ai.agent.skill.service.SkillPackageService;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class SkillPackageController {

    private final SkillPackageService skillPackageService;

    @GetMapping("/skill-packages")
    public Result<List<SkillPackageVO>> list() {
        return Results.success(skillPackageService.listByUser());
    }

    @PostMapping("/skill-packages/import")
    public Result<String> importFromFolder(@RequestBody SkillPackageImportRequest request) {
        return Results.success(skillPackageService.importFromFolder(request));
    }

    @PostMapping("/skill-packages/{id}/refresh")
    public Result<Void> refresh(@PathVariable String id) {
        skillPackageService.refresh(id);
        return Results.success();
    }

    @DeleteMapping("/skill-packages/{id}")
    public Result<Void> delete(@PathVariable String id) {
        skillPackageService.delete(id);
        return Results.success();
    }
}
