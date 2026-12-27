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
 * One uploaded image attachment of an APP room.
 *
 * <p>The binary lives under {@code {workspace}/{userId}/{appId}/attachments/{storageName}},
 * which is outside {@code output}: attachments never enter version snapshots or the app file
 * tree. Rows are referenced by run/message JSON snapshots and are cleaned up with the app.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_app_attachment")
public class AppAttachmentDO {

    @TableId(type = IdType.INPUT)
    private String id;

    private String roomId;

    private String userId;

    private String conversationId;

    private String fileName;

    private String mimeType;

    private Long sizeBytes;

    /** File name on disk: {@code {attachmentId}.{ext}}. */
    private String storageName;

    private Date createTime;
}
