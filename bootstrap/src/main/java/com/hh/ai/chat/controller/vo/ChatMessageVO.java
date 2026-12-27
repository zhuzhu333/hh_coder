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
package com.hh.ai.chat.controller.vo;

import com.hh.ai.app.controller.vo.AppAttachmentVO;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot;
import lombok.Builder;
import lombok.Data;

import java.util.Date;
import java.util.List;

@Data
@Builder
public class ChatMessageVO {

    private String id;

    private String roomId;

    private String senderType;

    private String senderId;

    private String senderName;

    private String senderAvatar;

    private String content;

    private String toolEvents;

    private String runId;

    /** Build conversation id (filled by the app messages endpoint). */
    private String conversationId;

    /** Uploaded images attached to this message; null when none. */
    private List<AppAttachmentVO> attachments;

    /** Skill / MCP mounts used by this message's run; null when none. */
    private AppCapabilitySnapshot capabilities;

    private Date createTime;
}
