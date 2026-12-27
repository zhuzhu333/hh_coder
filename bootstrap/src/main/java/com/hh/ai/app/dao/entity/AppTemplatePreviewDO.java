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
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

/**
 * Per-template preview runtime state: at most one row per app template, holding the
 * shared preview container, stable host port and the workspace hashes used to decide rebuilds.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@TableName("t_app_template_preview")
public class AppTemplatePreviewDO {

    /** 模板 ID（{@code t_app_template.id}），一个模板至多一行；不设外键。 */
    @TableId(type = IdType.INPUT)
    private String templateId;

    /** 预览提供方，固定 {@code docker}。 */
    private String provider;

    /** 规范容器名 {@code hh-tpl-{templateId}}。 */
    private String containerName;

    /**
     * Docker 完整/截断 ID（诊断用）。{@code ALWAYS} 更新策略保证置空（ERROR/容器不存在）能落库：
     * MyBatis-Plus 默认 {@code NOT_NULL} 会跳过 null 字段，而服务层所有 {@code updateById}
     * 都是对 {@code selectById} 读出的整行修改，显式写 null 才是期望语义。
     */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String containerId;

    /** 持久化宿主端口（127.0.0.1 绑定，端口稳定不复用给其他模板）。 */
    private Integer hostPort;

    /** 持久化预览 URL（遵循 {@code hh.app.preview-host}）。 */
    private String previewUrl;

    /** {@code STOPPED / STARTING / RUNNING / ERROR}。 */
    private String status;

    /** 当前预览工作区已校验的模板 {@code tree_hash}。 */
    private String treeHash;

    /** {@code package.json + package-lock.json} 的 SHA-256。 */
    private String dependencyHash;

    /** 面向用户的可读错误（脱敏、限 500 字）；{@code RUNNING/STOPPED} 时必须为 NULL。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String lastError;

    /** {@code ERROR} 时的分类：{@code A020012/A020013/B020001/B020005}；其余状态为 NULL。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String errorCode;

    /** 最近活跃时间：建行、启动成功、续期、对账发现健康容器时更新；用于空闲回收与 LRU。 */
    private Date lastActiveTime;

    private Date createTime;

    private Date updateTime;
}
