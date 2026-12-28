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
package com.hh.ai.app.dao.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_app_run")
public class AppRunDO {

    @TableId(type = IdType.INPUT)
    private String id;

    private String roomId;

    private String userId;

    private String agentId;

    private String prompt;

    /** Build conversation the run was submitted in; also the Agent runtime session id. */
    private String conversationId;

    private String clientRequestId;

    private String status;

    private String phase;

    private String baseVersionId;

    private String resultVersionId;

    private String modelConfigId;

    private String modelName;

    private String errorCode;

    private String errorMessage;

    /** JSON string containing the run-scoped capability snapshot (skills/mcpConfigs). */
    private String capabilities;

    /** JSON string containing the run-scoped uploaded image attachment descriptors. */
    private String attachments;

    /** When set, this run starts from the failed-work draft of the referenced earlier run. */
    private String draftRunId;

    /** JSON string containing the final gate verification result. */
    private String verification;

    /** JSON string containing optional token usage. */
    private String tokenUsage;

    private Date createTime;

    private Date startTime;

    private Date endTime;

    private Date updatedTime;
}
