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
package com.hh.ai.app.controller.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;
import java.util.List;

/**
 * Build conversation summary shown in the workbench conversation bar.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AppConversationVO {

    private String id;

    private Integer seqNo;

    private String title;

    private boolean current;

    private Integer messageCount;

    /** Mounted Skill package ids of this conversation; always an array (empty by default). */
    @Builder.Default
    private List<String> skillIds = List.of();

    /** Mounted MCP config ids of this conversation; always an array (empty by default). */
    @Builder.Default
    private List<String> mcpConfigIds = List.of();

    private Date createTime;

    private Date updateTime;
}
