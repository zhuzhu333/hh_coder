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
package com.hh.ai.model.controller;

import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.web.Results;
import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.service.ModelConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class ModelConfigController {

    private final ModelConfigService modelConfigService;

    @GetMapping("/model-configs")
    public Result<List<ModelConfigVO>> list() {
        return Results.success(modelConfigService.listByUser());
    }

    @PostMapping("/model-configs")
    public Result<String> create(@RequestBody ModelConfigCreateRequest request) {
        return Results.success(modelConfigService.create(request));
    }

    @PutMapping("/model-configs/{id}")
    public Result<Void> update(@PathVariable String id, @RequestBody ModelConfigUpdateRequest request) {
        modelConfigService.update(id, request);
        return Results.success();
    }

    @DeleteMapping("/model-configs/{id}")
    public Result<Void> delete(@PathVariable String id) {
        modelConfigService.delete(id);
        return Results.success();
    }

    @PostMapping("/model-configs/{id}/enable")
    public Result<Void> enable(@PathVariable String id) {
        modelConfigService.enable(id);
        return Results.success();
    }

    @PostMapping("/model-configs/test")
    public Result<List<String>> test(@RequestBody ModelConfigTestRequest request) {
        return Results.success(modelConfigService.test(request));
    }
}
