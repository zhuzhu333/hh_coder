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

import com.hh.ai.app.model.VerifyResult;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AppRunVO {

    private String id;

    private String runId;

    private String appId;

    private String prompt;

    /** Build conversation the run belongs to (optional, may be null for legacy runs). */
    private String conversationId;

    private String status;

    private String phase;

    private String baseVersionId;

    private String resultVersionId;

    private Integer resultVersionNo;

    private String errorCode;

    private String errorMessage;

    private String modelName;

    /** Failed-run id whose draft this run restored (null for normal runs). */
    private String draftRunId;

    /** True when a failed-work draft snapshot is available for this run. */
    private Boolean draftAvailable;

    /** Uploaded image attachment snapshots of this run; null when the run had no images. */
    private List<AppAttachmentVO> attachments;

    /** Skill / MCP capability snapshot of this run; null when nothing was mounted. */
    private AppCapabilitySnapshot capabilities;

    private VerifyResult verification;

    private Date createTime;

    private Date startTime;

    private Date endTime;
}
