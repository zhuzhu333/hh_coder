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
package com.hh.ai;

import com.hh.ai.config.AgentRuntimeProperties;
import com.hh.ai.config.SkillCenterProperties;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.app.config.AppProperties;
import com.mzt.logapi.starter.annotation.EnableLogRecord;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * hh_coder 核心应用启动类
 */
@SpringBootApplication
@EnableScheduling
@EnableLogRecord(tenant = "hh_coder", proxyTargetClass = true)
@EnableConfigurationProperties({SkillCenterProperties.class, WorkspaceProperties.class, AgentRuntimeProperties.class,
        AppProperties.class})
@MapperScan(basePackages = {
        "com.hh.ai.user.dao.mapper",
        "com.hh.ai.model.dao.mapper",
        "com.hh.ai.agent.dao.mapper",
        "com.hh.ai.chat.dao.mapper",
        "com.hh.ai.agent.mcp.dao.mapper",
        "com.hh.ai.agent.skill.dao.mapper",
        "com.hh.ai.app.dao.mapper"
})
public class HhApplication {

    public static void main(String[] args) {
        SpringApplication.run(HhApplication.class, args);
    }
}
