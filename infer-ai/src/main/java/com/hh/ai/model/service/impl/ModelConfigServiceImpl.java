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
package com.hh.ai.model.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.hh.ai.model.service.ModelConfigService;
import lombok.RequiredArgsConstructor;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
public class ModelConfigServiceImpl implements ModelConfigService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();

    private final ModelConfigMapper modelConfigMapper;

    @Override
    public List<ModelConfigVO> listByUser() {
        String userId = currentUserId();
        return modelConfigMapper.selectList(
                        Wrappers.lambdaQuery(ModelConfigDO.class)
                                .eq(ModelConfigDO::getUserId, userId)
                                .eq(ModelConfigDO::getDeleted, 0)
                                .orderByDesc(ModelConfigDO::getUpdateTime))
                .stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public String create(ModelConfigCreateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String userId = currentUserId();
        String name = requireText(request.getName(), "Name cannot be empty");
        ensureNameAvailable(userId, name, null);

        ModelConfigDO record = ModelConfigDO.builder()
                .userId(userId)
                .name(name)
                .provider(trimToNull(request.getProvider()))
                .apiKey(trimToNull(request.getApiKey()))
                .endpointUrl(trimToNull(request.getEndpointUrl()))
                .modelName(trimToNull(request.getModelName()))
                .deleted(0)
                .build();
        modelConfigMapper.insert(record);
        return record.getId();
    }

    @Override
    public void update(String id, ModelConfigUpdateRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        ModelConfigDO record = loadCurrentUserRecord(id);
        String userId = currentUserId();

        if (request.getName() != null) {
            String name = requireText(request.getName(), "Name cannot be empty");
            if (!name.equals(record.getName())) {
                ensureNameAvailable(userId, name, record.getId());
            }
            record.setName(name);
        }
        if (request.getProvider() != null) {
            record.setProvider(trimToNull(request.getProvider()));
        }
        if (request.getApiKey() != null) {
            record.setApiKey(trimToNull(request.getApiKey()));
        }
        if (request.getEndpointUrl() != null) {
            record.setEndpointUrl(trimToNull(request.getEndpointUrl()));
        }
        if (request.getModelName() != null) {
            record.setModelName(trimToNull(request.getModelName()));
        }

        modelConfigMapper.updateById(record);
    }

    @Override
    public void delete(String id) {
        ModelConfigDO record = loadCurrentUserRecord(id);
        modelConfigMapper.deleteById(record.getId());
    }

    @Override
    public List<String> test(ModelConfigTestRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        String endpointUrl = requireText(request.getEndpointUrl(), "Endpoint URL cannot be empty");
        String apiKey = requireText(request.getApiKey(), "API Key cannot be empty");
        String url = endpointUrl.replaceAll("/+$", "") + "/v1/models";

        Request httpRequest = new Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer " + apiKey)
                .build();
        try (Response response = HTTP_CLIENT.newCall(httpRequest).execute()) {
            ResponseBody responseBody = response.body();
            String body = responseBody == null ? "" : responseBody.string();
            if (!response.isSuccessful()) {
                throw new ClientException("Connectivity test failed: HTTP " + response.code() + " " + body);
            }
            return parseModelIds(body);
        } catch (IOException ex) {
            throw new ClientException("Connectivity test failed: " + ex.getMessage());
        }
    }

    private ModelConfigDO loadCurrentUserRecord(String id) {
        String recordId = requireText(id, "Model config id cannot be empty");
        String userId = currentUserId();
        ModelConfigDO record = modelConfigMapper.selectOne(
                Wrappers.lambdaQuery(ModelConfigDO.class)
                        .eq(ModelConfigDO::getId, recordId)
                        .eq(ModelConfigDO::getUserId, userId)
                        .eq(ModelConfigDO::getDeleted, 0));
        if (record == null) {
            throw new ClientException("Model config does not exist");
        }
        return record;
    }

    private void ensureNameAvailable(String userId, String name, String excludeId) {
        ModelConfigDO existing = modelConfigMapper.selectOne(
                Wrappers.lambdaQuery(ModelConfigDO.class)
                        .eq(ModelConfigDO::getUserId, userId)
                        .eq(ModelConfigDO::getName, name)
                        .eq(ModelConfigDO::getDeleted, 0)
                        .ne(excludeId != null, ModelConfigDO::getId, excludeId));
        if (existing != null) {
            throw new ClientException("Model config name already exists");
        }
    }

    private List<String> parseModelIds(String body) {
        try {
            JsonNode dataNode = OBJECT_MAPPER.readTree(body).path("data");
            if (!dataNode.isArray()) {
                throw new ClientException("Connectivity test failed: response data is not an array");
            }
            List<String> result = new ArrayList<>();
            for (JsonNode item : dataNode) {
                String id = trimToNull(item.path("id").asText(null));
                if (id != null) {
                    result.add(id);
                }
            }
            return result;
        } catch (IOException ex) {
            throw new ClientException("Connectivity test failed: invalid JSON response");
        }
    }

    private ModelConfigVO toVO(ModelConfigDO record) {
        return ModelConfigVO.builder()
                .id(record.getId())
                .name(record.getName())
                .provider(record.getProvider())
                .endpointUrl(record.getEndpointUrl())
                .modelName(record.getModelName())
                .createTime(record.getCreateTime())
                .updateTime(record.getUpdateTime())
                .build();
    }

    private String currentUserId() {
        return UserContext.requireUser().getUserId();
    }

    private String requireText(String value, String message) {
        String result = trimToNull(value);
        if (result == null) {
            throw new ClientException(message);
        }
        return result;
    }

    private String trimToNull(String value) {
        return StringUtils.hasText(value) ? value.trim() : null;
    }
}
