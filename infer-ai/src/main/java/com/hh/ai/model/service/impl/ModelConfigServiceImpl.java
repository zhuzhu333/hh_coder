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
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.model.config.DynamicModelFactory;
import com.hh.ai.model.controller.request.ModelConfigCreateRequest;
import com.hh.ai.model.controller.request.ModelConfigTestRequest;
import com.hh.ai.model.controller.request.ModelConfigUpdateRequest;
import com.hh.ai.model.controller.vo.ModelConfigVO;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import com.hh.ai.model.service.ModelConfigService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.UserMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class ModelConfigServiceImpl implements ModelConfigService {

    private final ModelConfigMapper modelConfigMapper;
    private final DynamicModelFactory modelFactory;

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
                .supportsVision(Boolean.TRUE.equals(request.getSupportsVision()) ? 1 : 0)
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
        if (request.getSupportsVision() != null) {
            record.setSupportsVision(request.getSupportsVision() ? 1 : 0);
        }

        modelConfigMapper.updateById(record);
    }

    @Override
    public void delete(String id) {
        ModelConfigDO record = loadCurrentUserRecord(id);
        modelConfigMapper.deleteById(record.getId());
    }

    @Override
    public void enable(String id) {
        ModelConfigDO record = loadCurrentUserRecord(id);
        String userId = currentUserId();
        ModelConfigDO disable = new ModelConfigDO();
        disable.setEnabled(0);
        modelConfigMapper.update(disable, Wrappers.lambdaUpdate(ModelConfigDO.class)
                .eq(ModelConfigDO::getUserId, userId)
                .eq(ModelConfigDO::getDeleted, 0));
        record.setEnabled(1);
        modelConfigMapper.updateById(record);
    }

    @Override
    public ModelConfigDO getDefaultForUser(String userId) {
        if (!StringUtils.hasText(userId)) {
            return null;
        }
        return modelConfigMapper.selectOne(Wrappers.lambdaQuery(ModelConfigDO.class)
                .eq(ModelConfigDO::getUserId, userId)
                .eq(ModelConfigDO::getEnabled, 1)
                .eq(ModelConfigDO::getDeleted, 0)
                .last("LIMIT 1"));
    }

    @Override
    public List<String> test(ModelConfigTestRequest request) {
        if (request == null) {
            throw new ClientException("Request cannot be empty");
        }
        ModelConfigDO config = loadCurrentUserTestRecord(request);
        try {
            ReActAgent agent =
                    ReActAgent.builder()
                            .name("ModelStringDemo")
                            .sysPrompt("You are a concise assistant. Reply in one sentence.")
                            .model(modelFactory.createChatModel(config))
                            .maxIters(1)
                            .build();

            Msg response = agent.call(List.of(new UserMessage("What is 2 + 2?"))).block();
            String content = response == null ? null : trimToNull(response.getTextContent());
            if (content == null) {
                throw new ClientException("Connectivity test failed: empty model response");
            }
            return List.of(content);
        } catch (ClientException ex) {
            throw ex;
        } catch (Exception ex) {
            String failureMessage = connectivityFailureMessage(config, ex);
            log.warn(
                    "Model connectivity test failed. configId={}, provider={}, model={}, apiKey={}, error={}",
                    config.getId(),
                    config.getProvider(),
                    config.getModelName(),
                    maskApiKey(config.getApiKey()),
                    failureMessage);
            throw new ClientException(failureMessage);
        }
    }

    private ModelConfigDO loadCurrentUserTestRecord(ModelConfigTestRequest request) {
        if (StringUtils.hasText(request.getId())) {
            return loadCurrentUserRecord(request.getId());
        }
        String endpointUrl = requireText(request.getEndpointUrl(), "Model config id or endpoint URL cannot be empty");
        String userId = currentUserId();
        ModelConfigDO record = modelConfigMapper.selectOne(
                Wrappers.lambdaQuery(ModelConfigDO.class)
                        .eq(ModelConfigDO::getUserId, userId)
                        .eq(ModelConfigDO::getEndpointUrl, endpointUrl)
                        .eq(ModelConfigDO::getDeleted, 0)
                        .orderByDesc(ModelConfigDO::getUpdateTime)
                        .last("LIMIT 1"));
        if (record == null) {
            throw new ClientException("Model config does not exist");
        }
        return record;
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

    private ModelConfigVO toVO(ModelConfigDO record) {
        return ModelConfigVO.builder()
                .id(record.getId())
                .name(record.getName())
                .provider(record.getProvider())
                .endpointUrl(record.getEndpointUrl())
                .modelName(record.getModelName())
                .enabled(Integer.valueOf(1).equals(record.getEnabled()))
                .supportsVision(Integer.valueOf(1).equals(record.getSupportsVision()))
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

    private String connectivityFailureMessage(ModelConfigDO config, Exception ex) {
        String message = ex.getMessage();
        if (message != null && message.contains("status 404")) {
            return "Connectivity test failed: endpoint URL is not a valid model API endpoint ("
                    + config.getEndpointUrl() + ")";
        }
        return "Connectivity test failed: " + abbreviate(message, 200);
    }

    private String maskApiKey(String apiKey) {
        if (!StringUtils.hasText(apiKey)) {
            return "";
        }
        String value = apiKey.trim();
        if (value.length() <= 8) {
            return "****";
        }
        return value.substring(0, 4) + "****" + value.substring(value.length() - 4);
    }

    private String abbreviate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength) + "...";
    }
}
