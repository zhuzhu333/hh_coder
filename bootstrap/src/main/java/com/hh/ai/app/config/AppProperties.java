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
package com.hh.ai.app.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;

/**
 * 应用工坊（App Studio）配置项，绑定 {@code hh.app.*}。
 *
 * <p>默认值与 {@code docs/superpowers/plans/2026-12-25-app-studio-m1-tasks.md} §3.5 保持一致。
 * 所有字段均带默认值，{@code application.yaml}/环境变量可覆盖。</p>
 */
@Data
@ConfigurationProperties(prefix = "hh.app")
public class AppProperties {

    /** M1 唯一内置 starter 模板。 */
    private String template = "vite-react-ts";

    /** 应用运行时 Docker 镜像。 */
    private String runtimeImage = "hh-coder-app-runtime:local";

    /** 预览宿主端口范围下限（含）。 */
    private int previewPortMin = 20000;

    /** 预览宿主端口范围上限（含）。 */
    private int previewPortMax = 20999;

    /** 可选：对外可访问的预览主机名，空则使用 127.0.0.1 / 当前 hostname。 */
    private String previewHost = "";

    /** 出网模式：public=允许公网出网（已确认）；allowlist=P1 可选。 */
    private String egressMode = "public";

    /** 运行时容器闲置回收 TTL。 */
    private Duration containerIdleTtl = Duration.ofMinutes(30);

    /** 容器创建/启动超时。 */
    private Duration containerStartTimeout = Duration.ofSeconds(60);

    /** npm ci/install 超时。 */
    private Duration npmInstallTimeout = Duration.ofMinutes(5);

    /** 运行容器内存限制（MB）。 */
    private int memoryMb = 2048;

    /** 运行容器 CPU 限制。 */
    private double cpuCount = 2.0;

    /** 运行容器进程数限制。 */
    private int pidsLimit = 256;

    /** 单 run 总超时。 */
    private Duration runTimeout = Duration.ofMinutes(15);

    /** 自动修复最大轮数。 */
    private int maxRepairRounds = 3;

    /** 单 run 工具调用次数上限。 */
    private int maxToolCalls = 120;

    /** 单工具默认超时。 */
    private Duration toolTimeout = Duration.ofSeconds(120);

    /** 构建验证超时。 */
    private Duration buildTimeout = Duration.ofSeconds(180);

    /** 版本保留数量。 */
    private int versionKeepCount = 50;

    /** npm 镜像源，空则使用容器默认。 */
    private String npmRegistry = "";

    /** 单用户/全局最大并发 run 数。 */
    private int maxConcurrentRuns = 2;

    /** 快照根目录；空则使用 {@code {hh.workspace.base-dir}/_app_versions}。 */
    private String snapshotDir = "";

    /** Docker CLI 可执行命令。 */
    private String dockerCommand = "docker";

    /** 孤儿容器/闲置容器清理间隔。 */
    private Duration cleanupInterval = Duration.ofMinutes(1);

    /**
     * 是否允许公网出网（public 模式）。
     *
     * @return {@code egressMode} 忽略大小写等于 {@code public} 时返回 true
     */
    public boolean publicEgress() {
        return "public".equalsIgnoreCase(trimToEmpty(egressMode));
    }

    /**
     * 计算预览 URL。
     *
     * @param port 宿主端口
     * @return 默认 {@code http://127.0.0.1:{port}}；配置了 {@code previewHost} 时为 {@code http://{host}:{port}}
     */
    public String previewUrl(int port) {
        String host = trimToEmpty(previewHost);
        return "http://" + (host.isEmpty() ? "127.0.0.1" : host) + ":" + port;
    }

    /**
     * 解析快照根目录。
     *
     * @param workspaceBaseDir 工作区根目录（{@code hh.workspace.base-dir}）
     * @return 配置了 {@code snapshotDir} 时使用配置值，否则为 {@code {workspaceBaseDir}/_app_versions}
     */
    public Path snapshotRoot(Path workspaceBaseDir) {
        String configured = trimToEmpty(snapshotDir);
        if (!configured.isEmpty()) {
            return Paths.get(configured).toAbsolutePath().normalize();
        }
        if (workspaceBaseDir == null) {
            throw new IllegalStateException("workspace base dir is required when hh.app.snapshot-dir is empty");
        }
        return workspaceBaseDir.toAbsolutePath().normalize().resolve("_app_versions");
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
