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

/**
 * One build conversation (agent session) of an APP room.
 *
 * <p>The default conversation mirrors the room ({@code id = room.id}, {@code seqNo = 0});
 * conversations created from the workbench use {@code id = "{appId}-c{seqNo}"}. The id is
 * also the Agent runtime {@code sessionId} so a new conversation resets the model context.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_app_conversation")
public class AppConversationDO {

    @TableId(type = IdType.INPUT)
    private String id;

    private String roomId;

    private String userId;

    private Integer seqNo;

    /** JSON array of mounted Skill package ids (null/blank reads as empty). */
    private String skillIds;

    /** JSON array of mounted MCP config ids (null/blank reads as empty). */
    private String mcpConfigIds;

    private Date createTime;

    private Date updateTime;
}
