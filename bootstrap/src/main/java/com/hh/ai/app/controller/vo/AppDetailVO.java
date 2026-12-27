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

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AppDetailVO {

    private String id;

    private String name;

    private String template;

    /** Display name of the template; for custom app templates. */
    private String templateName;

    private String activeVersionId;

    private Integer activeVersionNo;

    /** Current build conversation id; null pointer falls back to the app id. */
    private String currentConversationId;

    private boolean defaultModelReady;

    /** True when the user's enabled default model accepts image input ({@code supports_vision=1}). */
    private boolean defaultModelSupportsVision;

    private AppRunVO currentRun;

    private AppRunVO latestRun;

    private AppPreviewVO preview;

    private Date createTime;

    private Date updateTime;
}
