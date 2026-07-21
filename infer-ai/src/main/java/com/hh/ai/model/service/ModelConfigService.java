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
package com.hh.ai.model.service;

import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;

import java.util.List;

/**
 * Model config service interface
 */
public interface ModelConfigService {

    /**
     * List all configs for current user
     */
    List<ModelConfigVO> listByUser();

    /**
     * Create a model config
     */
    String create(ModelConfigCreateRequest request);

    /**
     * Update a model config
     */
    void update(String id, ModelConfigUpdateRequest request);

    /**
     * Delete a model config (soft delete)
     */
    void delete(String id);

    /**
     * Test connectivity, return available model IDs
     */
    List<String> test(ModelConfigTestRequest request);
}
