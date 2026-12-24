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
package com.hh.ai.app.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.dao.mapper.AgentMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.framework.exception.ServiceException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * Manages the system-reserved {@code APP_BUILDER} agent row per user.
 *
 * <p>The builder agent is not user-configurable in M1: its system prompt is loaded from the
 * built-in resource {@code prompts/app-builder.md} and its {@code model_config_id} is left
 * empty so every run resolves the user's currently enabled default model. It is hidden from
 * the AI employee management APIs and cannot be edited/deleted by users.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AppBuilderAgentService {

    private static final String PROMPT_RESOURCE = "prompts/app-builder.md";

    private final AgentMapper agentMapper;

    private volatile String cachedPrompt;

    /**
     * Returns the system builder agent for the user, creating it on first use and refreshing
     * the built-in prompt when the resource changes.
     */
    public AgentDO ensureBuilderAgent(String userId) {
        if (!StringUtils.hasText(userId)) {
            throw new ServiceException("应用构建用户不能为空");
        }
        String prompt = builderPrompt();
        AgentDO existing = findBuilderAgent(userId);
        if (existing != null) {
            boolean dirty = false;
            if (!prompt.equals(existing.getSysPrompt())) {
                existing.setSysPrompt(prompt);
                dirty = true;
            }
            if (StringUtils.hasText(existing.getModelConfigId())) {
                existing.setModelConfigId("");
                dirty = true;
            }
            if (!AppConstants.BUILDER_AGENT_NAME.equals(existing.getName())) {
                existing.setName(AppConstants.BUILDER_AGENT_NAME);
                dirty = true;
            }
            if (dirty) {
                existing.setUpdateTime(new Date());
                agentMapper.updateById(existing);
            }
            return existing;
        }
        Date now = new Date();
        AgentDO created = AgentDO.builder()
                .id(IdWorker.getIdStr())
                .userId(userId)
                .name(AppConstants.BUILDER_AGENT_NAME)
                .description(AppConstants.BUILDER_AGENT_DESCRIPTION)
                .avatarUrl(null)
                .sysPrompt(prompt)
                .modelConfigId("")
                .skillPath(null)
                .mcpConfig(null)
                .agentType(AppConstants.AGENT_TYPE_APP_BUILDER)
                .createTime(now)
                .updateTime(now)
                .deleted(0)
                .build();
        try {
            agentMapper.insert(created);
            log.info("System app builder agent created. userId={}, agentId={}", userId, created.getId());
            return created;
        } catch (DuplicateKeyException ex) {
            AgentDO raced = findBuilderAgent(userId);
            if (raced != null) {
                return raced;
            }
            throw ex;
        }
    }

    public AgentDO findBuilderAgent(String userId) {
        if (!StringUtils.hasText(userId)) {
            return null;
        }
        return agentMapper.selectOne(Wrappers.lambdaQuery(AgentDO.class)
                .eq(AgentDO::getUserId, userId)
                .eq(AgentDO::getAgentType, AppConstants.AGENT_TYPE_APP_BUILDER)
                .eq(AgentDO::getDeleted, 0)
                .last("LIMIT 1"));
    }

    /** Built-in prompt text loaded from {@code prompts/app-builder.md}. */
    public String builderPrompt() {
        String prompt = cachedPrompt;
        if (prompt != null) {
            return prompt;
        }
        synchronized (this) {
            if (cachedPrompt != null) {
                return cachedPrompt;
            }
            try {
                ClassPathResource resource = new ClassPathResource(PROMPT_RESOURCE);
                cachedPrompt = StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
                return cachedPrompt;
            } catch (IOException ex) {
                throw new ServiceException("应用构建师提示词资源缺失：" + PROMPT_RESOURCE, ex,
                        com.hh.ai.app.enums.AppErrorCode.APP_INTERNAL_ERROR);
            }
        }
    }
}
