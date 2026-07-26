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
package com.hh.ai.agent.controller.vo;

import lombok.Builder;
import lombok.Data;

import java.util.Date;
import java.util.List;

@Data
@Builder
public class AgentVO {

    private String id;

    private String name;

    private String description;

    private String avatarUrl;

    private String sysPrompt;

    private String modelConfigId;

    private String skillPath;

    private String skillName;

    private String mcpConfig;

    private List<String> skillIds;

    private List<String> skillNames;

    private List<String> mcpConfigIds;

    private Integer mcpServerCount;

    private String modelSource;

    private Date createTime;

    private Date updateTime;
}
