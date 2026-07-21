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

import cn.hutool.core.lang.Assert;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.hh.ai.model.service.ModelConfigService;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Model config service implementation
 */
@Service
public class ModelConfigServiceImpl implements ModelConfigService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient();

    private final ModelConfigMapper modelConfigMapper;

    public ModelConfigServiceImpl(ModelConfigMapper modelConfigMapper) {
        this.modelConfigMapper = modelConfigMapper;
    }

    @Override
    public List<ModelConfigVO> listByUser() {
        String userId = UserContext.getUserId();
        Assert.notBlank(userId, () -> new ClientException("current user not logged in"));

        List<ModelConfigDO> records = modelConfigMapper.selectList(
                Wrappers.lambdaQuery(ModelConfigDO.class)
.eq(ModelConfigDO::getUserId, userId));
);

        return records.stream().map(this::toVO).toList();
    }

    @Override
    public String create(ModelConfigCreateRequest request) {
        Assert.notNull(request, () -> new ClientException("request must not be null"));
        String name = StrUtil.trimToNull(request.getName());
        Assert.notBlank(name, () -> new ClientException("name must not be blank"));

        String userId = UserContext.getUserId();
        Assert.notBlank(userId, () -> new ClientException("current user not logged in"));

        ensureNameAvailable(name, userId, null);

        ModelConfigDO record = ModelConfigDO.builder()
                .userId(userId)
                .name(name)
                .provider(StrUtil.trimToNull(request.getProvider()))
                .apiKey(StrUtil.trimToNull(request.getApiKey()))
                .endpointUrl(StrUtil.trimToNull(request.getEndpointUrl()))
                .modelName(StrUtil.trimToNull(request.getModelName()))
                .build();

        modelConfigMapper.insert(record);
        return record.getId();
    }


    @Override
    public void update(String id, ModelConfigUpdateRequest request) {
        Assert.notNull(request, () -> new ClientException("request must not be null"));
        ModelConfigDO record = loadById(id);

        String name = StrUtil.trimToNull(request.getName());
        if (name != null) {
            Assert.notBlank(name, () -> new ClientException("name must not be blank"));
            if (!name.equals(record.getName())) {
                ensureNameAvailable(name, record.getUserId(), id);
                record.setName(name);
            }
        }

        String provider = StrUtil.trimToNull(request.getProvider());
        if (provider != null) {
            record.setProvider(provider);
        }

        String apiKey = StrUtil.trimToNull(request.getApiKey());
        if (apiKey != null) {
            record.setApiKey(apiKey);
        }

        String endpointUrl = StrUtil.trimToNull(request.getEndpointUrl());
        if (endpointUrl != null) {
            record.setEndpointUrl(endpointUrl);
        }

        String modelName = StrUtil.trimToNull(request.getModelName());
        if (modelName != null) {
            record.setModelName(modelName);
        }

        modelConfigMapper.updateById(record);
    }

    @Override
    public void delete(String id) {
        ModelConfigDO record = loadById(id);
        modelConfigMapper.deleteById(record.getId());
    }

    @Override
    public List<String> test(ModelConfigTestRequest request) {
        Assert.notNull(request, () -> new ClientException("request must not be null"));
        String endpointUrl = StrUtil.trimToNull(request.getEndpointUrl());
        Assert.notBlank(endpointUrl, () -> new ClientException("endpoint URL must not be blank"));
        String apiKey = StrUtil.trimToNull(request.getApiKey());
        Assert.notBlank(apiKey, () -> new ClientException("API key must not be blank"));

        String url = endpointUrl.endsWith("/") ? endpointUrl + "v1/models" : endpointUrl + "/v1/models";
        Request httpRequest = new Request.Builder()
                .url(url)
                .header("Authorization", "Bearer " + apiKey)
                .get()
                .build();

        try (Response response = HTTP_CLIENT.newCall(httpRequest).execute()) {
            if (!response.isSuccessful()) {
                throw new ClientException("connectivity test failed, status: " + response.code());
            }
            String responseBody = response.body() != null ? response.body().string() : "";
            JsonNode root = OBJECT_MAPPER.readTree(responseBody);
            JsonNode data = root.get("data");
            if (data == null || !data.isArray()) {
                return Collections.emptyList();
            }
            List<String> modelIds = new ArrayList<>();
            for (JsonNode item : data) {
                JsonNode idNode = item.get("id");
                if (idNode != null && !idNode.isNull()) {
                    modelIds.add(idNode.asText());
                }
            }
            return modelIds;
        } catch (IOException e) {
            throw new ClientException("connectivity test failed", e);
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

    private ModelConfigDO loadById(String id) {
        Assert.notBlank(id, () -> new ClientException("id must not be blank"));
        ModelConfigDO record = modelConfigMapper.selectOne(
                Wrappers.lambdaQuery(ModelConfigDO.class).eq(ModelConfigDO::getId, id));
        Assert.notNull(record, () -> new ClientException("model config not found"));
        String userId = UserContext.getUserId();
        Assert.isTrue(record.getUserId().equals(userId), () -> new ClientException("access denied"));
        return record;
    }

    private void ensureNameAvailable(String name, String userId, String excludeId) {
        var query = Wrappers.lambdaQuery(ModelConfigDO.class)
                .eq(ModelConfigDO::getUserId, userId)
                .eq(ModelConfigDO::getName, name);
        if (excludeId != null) {
            query.ne(ModelConfigDO::getId, excludeId);
        }
        ModelConfigDO existing = modelConfigMapper.selectOne(query);
        Assert.isNull(existing, () -> new ClientException("model config name already exists"));
    }
}
