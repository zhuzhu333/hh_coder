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

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.Locale;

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

    /**
     * 公网预览 URL 模板；为空时保持本地端口模式（{@code http://{previewHost}:{port}}）。
     * 非空时按 {@code appId}/{@code port} 动态生成预览地址，例如
     * {@code https://{appId}.demo.example.com}；必须包含 {@code {appId}}，域名部分也必须包含它。
     */
    private String previewUrlTemplate = "";

    /** 预览 HMR 模式：{@code auto}（本地开启、公网关闭）、{@code on}、{@code off}。 */
    private String previewHmrMode = "auto";

    /** 后端内部预览目标查询接口与本地预览网关之间的共享令牌；公网预览模式下必填。 */
    private String previewGatewayToken = "";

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

    /** 运行容器进程/线程数限制（Chromium 单次启动约百线程，且需容纳 Vite 等基础进程）。 */
    private int pidsLimit = 1024;

    /** 单 run 总超时。 */
    private Duration runTimeout = Duration.ofMinutes(60);

    /** 自动修复最大轮数。 */
    private int maxRepairRounds = 3;

    /** 单 run 工具调用次数上限。 */
    private int maxToolCalls = 500;

    /**
     * 应用构建师单次 run 的最大推理轮数。AgentScope/Harness 默认仅 10 轮，复杂任务会在
     * 第 10 轮被强制收尾成一份进度总结并结束本次 run，需要用户手动回复"继续"。
     */
    private int maxAgentIters = 500;

    /** 截图工具回传图片块的最大 PNG 原始字节数，超过时仅返回截图产物路径。 */
    private int screenshotImageMaxBytes = 1024 * 1024;

    /** 回传视觉模型前压缩截图的最长边（像素）。 */
    private int screenshotImageMaxEdge = 1280;

    /** 会话上下文中保留的最近工具截图数量（更早的工具图片在格式化请求时省略）。 */
    private int screenshotRetainImages = 2;

    /** 门禁失败后在同一次 run 内自动回喂修复的最大轮次。 */
    private int gateRepairRounds = 2;

    /** 同一 run 内按源码指纹/参数缓存验证结果，重复调用短路。 */
    private boolean toolResultCacheEnabled = true;

    /** 文本 delta 事件合并落库的时间窗（毫秒）。 */
    private int eventDeltaFlushMs = 150;

    /** app_console / app_check 默认页面 settle 等待（毫秒）。 */
    private int consoleWaitDefaultMs = 1500;

    /** app_console / app_check 可接受的最大页面等待（毫秒）。 */
    private int consoleWaitMaxMs = 30000;

    /** run 启动时并行预热应用预览容器（首次容器创建/npm ci 不再阻塞 Agent 开始）。 */
    private boolean previewPrewarmEnabled = true;

    /** 运行时容器共享的 npm 缓存命名卷；空则每个容器使用自己的 home 缓存。 */
    private String npmCacheVolume = "hh-npm-cache";

    /** 最终失败/取消/超时前保存失败工作草稿快照（不进入版本列表、不影响激活版本）。 */
    private boolean draftSnapshotEnabled = true;

    /** 每个应用保留的最近失败草稿数量。 */
    private int draftKeepCount = 2;

    /** 失败草稿的保留时长。 */
    private Duration draftTtl = Duration.ofDays(7);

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

    /** 模板预览空闲回收 TTL；最近活跃早于 {@code now - TTL} 的 RUNNING 容器被停止（保留行/端口/工作区/卷）。 */
    private Duration templatePreviewIdleTtl = Duration.ofMinutes(30);

    /** 运行中（RUNNING+STARTING）模板预览容器数量上限；{@code <= 0} 表示不限制。 */
    private int templatePreviewMaxCount = 4;

    /**
     * 是否允许公网出网（public 模式）。
     *
     * @return {@code egressMode} 忽略大小写等于 {@code public} 时返回 true
     */
    public boolean publicEgress() {
        return "public".equalsIgnoreCase(trimToEmpty(egressMode));
    }

    /**
     * 校验公网预览相关配置（Spring 启动时调用，配置非法会阻止启动）。
     */
    @PostConstruct
    public void validatePreviewConfig() {
        normalizedHmrMode();
        if (publicPreviewMode()) {
            validatedPreviewUrlTemplate();
            if (trimToEmpty(previewGatewayToken).isEmpty()) {
                throw new IllegalStateException(
                        "hh.app.preview-gateway-token 不能为空：配置了 hh.app.preview-url-template 时必须提供预览网关共享令牌");
            }
        }
    }

    /**
     * 是否启用公网网关预览模式。
     *
     * @return {@code previewUrlTemplate} 非空白时 true
     */
    public boolean publicPreviewMode() {
        return !trimToEmpty(previewUrlTemplate).isEmpty();
    }

    /**
     * 当前模式是否启用 Vite HMR。
     *
     * <p>{@code auto} 时本地端口模式开启、公网网关模式关闭；{@code on}/{@code off} 显式覆盖。</p>
     *
     * @return 启用返回 true
     */
    public boolean previewHmrEnabled() {
        String mode = normalizedHmrMode();
        if ("on".equals(mode)) {
            return true;
        }
        if ("off".equals(mode)) {
            return false;
        }
        return !publicPreviewMode();
    }

    /**
     * 按当前模式计算应用/模板预览 URL。
     *
     * @param appId 应用 ID（应用预览）或模板 ID（模板预览），用于替换 {@code {appId}}
     * @param port  宿主端口，用于兼容替换 {@code {port}}
     * @return 配置了 URL 模板时为模板替换结果，否则与 {@link #previewUrl(int)} 一致
     */
    public String previewUrl(String appId, int port) {
        String template = trimToEmpty(previewUrlTemplate);
        if (template.isEmpty()) {
            return previewUrl(port);
        }
        if (appId == null || appId.trim().isEmpty()) {
            throw new IllegalStateException("预览 URL 模板需要非空的 appId");
        }
        return validatedPreviewUrlTemplate()
                .replace("{appId}", appId.trim())
                .replace("{port}", String.valueOf(port));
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

    private String normalizedHmrMode() {
        String mode = trimToEmpty(previewHmrMode).toLowerCase(Locale.ROOT);
        if (mode.isEmpty()) {
            return "auto";
        }
        if (!"auto".equals(mode) && !"on".equals(mode) && !"off".equals(mode)) {
            throw new IllegalStateException(
                    "hh.app.preview-hmr-mode 仅支持 auto/on/off，当前值: " + previewHmrMode);
        }
        return mode;
    }

    private String validatedPreviewUrlTemplate() {
        String template = trimToEmpty(previewUrlTemplate);
        if (template.isEmpty()) {
            return template;
        }
        if (!template.contains("{appId}")) {
            throw new IllegalStateException("hh.app.preview-url-template 必须包含 {appId} 占位符");
        }
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new IllegalStateException("hh.app.preview-url-template 不能包含空白或控制字符");
            }
        }
        String lower = template.toLowerCase(Locale.ROOT);
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            throw new IllegalStateException("hh.app.preview-url-template 必须以 http:// 或 https:// 开头");
        }
        int authorityStart = template.indexOf("://") + 3;
        String authority = template.substring(authorityStart);
        int authorityEnd = authority.length();
        for (char stop : new char[] {'/', '?', '#'}) {
            int index = authority.indexOf(stop);
            if (index >= 0 && index < authorityEnd) {
                authorityEnd = index;
            }
        }
        authority = authority.substring(0, authorityEnd);
        if (authority.contains("@")) {
            throw new IllegalStateException("hh.app.preview-url-template 域名部分不能包含用户信息");
        }
        if (!authority.contains("{appId}")) {
            throw new IllegalStateException("hh.app.preview-url-template 的域名部分必须包含 {appId} 占位符");
        }
        String sample = template
                .replace("{appId}", "preview-sample")
                .replace("{port}", "20000");
        try {
            URI uri = new URI(sample);
            if (uri.getHost() == null || uri.getHost().isEmpty()) {
                throw new IllegalStateException("hh.app.preview-url-template 缺少可解析的主机名");
            }
        } catch (URISyntaxException ex) {
            throw new IllegalStateException("hh.app.preview-url-template 不是合法的 URL 模板", ex);
        }
        return template;
    }
}
