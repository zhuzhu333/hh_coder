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
 * User-saved application template: an immutable copy of a source app version snapshot
 * plus an optional homepage thumbnail used as the template card background.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_app_template")
public class AppTemplateDO {

    @TableId(type = IdType.INPUT)
    private String id;

    private String userId;

    private String name;

    private String sourceAppId;

    private String sourceAppName;

    private String sourceVersionId;

    private Integer sourceVersionNo;

    /** Snapshot archive path relative to the app snapshot root. */
    private String snapshotPath;

    private String treeHash;

    private Integer fileCount;

    private Long sizeBytes;

    /** Homepage screenshot path relative to the app template root. */
    private String thumbnailPath;

    private Date createTime;

    private Date updateTime;
}
