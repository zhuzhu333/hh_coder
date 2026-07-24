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
package com.hh.ai.config.sandbox;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "agentscope.sandbox")
@Data
public class SandboxProperties {
    /** Docker daemon 地址（SSH 隧道本机端点） */
    private String dockerHost = "tcp://localhost:2375";

    /** 沙箱镜像 */
    private String image = "python:3.12-slim";

    /** 容器内工作区根目录 */
    private String workspaceRoot = "/workspace";

    /** 内存限制 (MB) */
    private int memoryMb = 512;

    /** CPU 核数 */
    private double cpuCount = 1.0;

    /** Docker 网络模式 */
    private String network = "bridge";

    /** 隔离范围 */
    private String isolationScope = "USER";

    /** 命令执行超时 (秒) */
    private int execTimeoutSeconds = 300;

    /** 容器启动超时 (秒) */
    private int startTimeoutSeconds = 120;
}
