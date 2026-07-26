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
package com.hh.ai.agent.mcp.controller;

import com.hh.ai.agent.mcp.controller.request.McpConfigCreateRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigImportRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigUpdateRequest;
import com.hh.ai.agent.mcp.controller.request.McpConfigValidateRequest;
import com.hh.ai.agent.mcp.controller.vo.McpConfigVO;
import com.hh.ai.agent.mcp.service.McpConfigService;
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

@RestController
@RequiredArgsConstructor
public class McpConfigController {

    private final McpConfigService mcpConfigService;

    @GetMapping("/mcp-configs")
    public Result<List<McpConfigVO>> list() {
        return Results.success(mcpConfigService.listByUser());
    }

    @PostMapping("/mcp-configs")
    public Result<String> create(@RequestBody McpConfigCreateRequest request) {
        return Results.success(mcpConfigService.create(request));
    }

    @PutMapping("/mcp-configs/{id}")
    public Result<Void> update(@PathVariable String id, @RequestBody McpConfigUpdateRequest request) {
        mcpConfigService.update(id, request);
        return Results.success();
    }

    @DeleteMapping("/mcp-configs/{id}")
    public Result<Void> delete(@PathVariable String id) {
        mcpConfigService.delete(id);
        return Results.success();
    }

    @PostMapping("/mcp-configs/import")
    public Result<String> importFromFolder(@RequestBody McpConfigImportRequest request) {
        return Results.success(mcpConfigService.importFromFolder(request));
    }

    @PostMapping("/mcp-configs/validate")
    public Result<McpConfigVO.Validation> validate(@RequestBody McpConfigValidateRequest request) {
        return Results.success(mcpConfigService.validate(request));
    }
}
