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
package com.hh.ai.app.runtime;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 应用运行时容器规格，可纯函数式生成 {@code docker run} 参数（便于单测）。
 *
 * <p>约定：</p>
 * <ul>
 *   <li>容器名 {@code hh-app-{appId}}（模板预览为 {@code hh-tpl-{templateId}}），label
 *       {@code hh.app.managed=true}、{@code hh.app.id}、{@code hh.app.user}、{@code hh.app.kind}；</li>
 *   <li>仅绑定应用根到 {@code /app}，{@code node_modules} 使用命名卷挂载到 {@code /app/node_modules}；</li>
 *   <li>预览端口仅绑定 {@code 127.0.0.1:{hostPort}:{containerPort}}；</li>
 *   <li>资源限制 {@code --memory}、{@code --cpus}、{@code --pids-limit}；</li>
 *   <li>仅当 {@code egressMode=public} 且 {@code capAdd} 含 {@code NET_ADMIN} 时追加 {@code --cap-add=NET_ADMIN}；</li>
 *   <li>不挂载 docker socket、宿主机敏感目录或快照目录。</li>
 * </ul>
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
public class ContainerSpec {

    /** Docker 容器名（{@code hh-app-{appId}}）。 */
    private String containerName;

    /** 运行时镜像，如 {@code hh-coder-app-runtime:local}。 */
    private String image;

    /**
     * 受管资源 ID（写入 {@code hh.app.id} label）：应用预览为 {@code appId}，
     * 模板预览为 {@code templateId}（不改字段名以最小化对既有测试的影响）。
     */
    private String appId;

    /** 所属用户 ID（写入 label）。 */
    private String userId;

    /**
     * 受管资源类型（写入 {@code hh.app.kind} label）：应用为 {@code app}，
     * 模板预览为 {@code template-preview}。
     */
    @Builder.Default
    private String kind = "app";

    /** 宿主预览端口（绑定 127.0.0.1）。 */
    private Integer hostPort;

    /** 容器内应用端口，默认 5173。 */
    @Builder.Default
    private int containerPort = 5173;

    /** 应用根目录（宿主机绝对路径，挂载到 /app）。 */
    private Path appRoot;

    /** node_modules 命名卷名，如 {@code hh-app-{appId}-modules}。 */
    private String nodeModulesVolume;

    /** 共享 npm 缓存命名卷（挂载到 /home/node/.npm），为空则不挂载。 */
    private String npmCacheVolume;

    /** 内存限制（MB），默认 2048。 */
    @Builder.Default
    private int memoryMb = 2048;

    /** CPU 限制（核），默认 2.0。 */
    @Builder.Default
    private double cpuCount = 2.0;

    /** 进程数限制（含线程），默认 1024。 */
    @Builder.Default
    private int pidsLimit = 1024;

    /** Vite HMR 客户端端口；为空或非正数时使用宿主端口。 */
    private Integer hmrPort;

    /**
     * 是否启用 Vite HMR，默认开启（本地端口模式）。公网预览模式关闭时，
     * {@code VITE_HMR_PORT} 置空以避免浏览器连接宿主端口，并向应用注入
     * {@code HH_PREVIEW_HMR=off} 供 starter 的 vite.config.ts 关闭 HMR。
     */
    @Builder.Default
    private boolean hmrEnabled = true;

    /** 出网模式，默认 public。 */
    @Builder.Default
    private String egressMode = "public";

    /** 额外环境变量（如 NPM_REGISTRY）。 */
    @Builder.Default
    private Map<String, String> extraEnv = new LinkedHashMap<>();

    /** 额外 capability；仅 {@code NET_ADMIN} 在 public 出网模式下生效。 */
    @Builder.Default
    private List<String> capAdd = new ArrayList<>();

    private static final String DEFAULT_DOCKER_COMMAND = "docker";
    private static final String DEFAULT_EGRESS_MODE = "public";
    private static final String NET_ADMIN = "NET_ADMIN";
    private static final Pattern CONTAINER_NAME_PATTERN = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.-]*");
    private static final Pattern KIND_PATTERN = Pattern.compile("[a-z][a-z0-9-]*");
    private static final Pattern ENV_KEY_PATTERN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    /**
     * 生成完整命令参数（以 {@code docker} 开头），等价于 {@code toDockerRunArgs("docker")}。
     *
     * @return 可直接交给 ProcessBuilder 的参数列表
     */
    public List<String> toDockerRunArgs() {
        return toDockerRunArgs(DEFAULT_DOCKER_COMMAND);
    }

    /**
     * 生成完整命令参数（以指定 docker 命令开头）。
     *
     * @param dockerCommand docker 可执行命令，空则使用 {@code docker}
     * @return 可直接交给 ProcessBuilder 的参数列表
     */
    public List<String> toDockerRunArgs(String dockerCommand) {
        List<String> args = new ArrayList<>();
        args.add(isBlank(dockerCommand) ? DEFAULT_DOCKER_COMMAND : dockerCommand.trim());
        args.addAll(toDockerArgs());
        return args;
    }

    /**
     * 生成 docker 子命令参数（以 {@code run -d} 开头，不含 docker 可执行命令）。
     *
     * @return docker 参数列表
     */
    public List<String> toDockerArgs() {
        validate();
        String appRootAbsolute = appRoot.toAbsolutePath().normalize().toString();
        String egress = isBlank(egressMode) ? DEFAULT_EGRESS_MODE : egressMode.trim();
        int effectiveHmrPort = hmrPort != null && hmrPort > 0 ? hmrPort : hostPort;

        List<String> args = new ArrayList<>();
        args.add("run");
        args.add("-d");
        // Run a tiny init (tini) as PID 1 so orphaned tool children (Chromium/crashpad/
        // esbuild) are reaped instead of becoming zombies that consume the pids cgroup.
        args.add("--init");
        args.add("--name");
        args.add(containerName);
        args.add("--label");
        args.add("hh.app.managed=true");
        args.add("--label");
        args.add("hh.app.id=" + appId);
        args.add("--label");
        args.add("hh.app.user=" + userId);
        args.add("--label");
        args.add("hh.app.kind=" + kind);
        args.add("-p");
        args.add("127.0.0.1:" + hostPort + ":" + containerPort);
        args.add("-v");
        args.add(appRootAbsolute + ":/app");
        if (!isBlank(nodeModulesVolume)) {
            args.add("-v");
            args.add(nodeModulesVolume.trim() + ":/app/node_modules");
        }
        if (!isBlank(npmCacheVolume)) {
            args.add("-v");
            args.add(npmCacheVolume.trim() + ":/home/node/.npm");
        }
        args.add("-e");
        args.add("VITE_HMR_PORT=" + (hmrEnabled ? effectiveHmrPort : ""));
        args.add("-e");
        args.add("HH_PREVIEW_HMR=" + (hmrEnabled ? "on" : "off"));
        args.add("-e");
        args.add("APP_PORT=" + containerPort);
        args.add("-e");
        args.add("HH_EGRESS_MODE=" + egress);

        if (extraEnv != null && !extraEnv.isEmpty()) {
            for (Map.Entry<String, String> entry : new TreeMap<>(extraEnv).entrySet()) {
                String key = entry.getKey();
                if (isBlank(key)) {
                    continue;
                }
                if (!ENV_KEY_PATTERN.matcher(key).matches()) {
                    throw new IllegalArgumentException("环境变量名非法: " + key);
                }
                String value = entry.getValue() == null ? "" : entry.getValue();
                if (value.indexOf('\0') >= 0) {
                    throw new IllegalArgumentException("环境变量值非法: " + key);
                }
                args.add("-e");
                args.add(key + "=" + value);
            }
        }

        args.add("--memory");
        args.add(memoryMb + "m");
        args.add("--cpus");
        args.add(formatCpu(cpuCount));
        args.add("--pids-limit");
        args.add(String.valueOf(pidsLimit));

        if (DEFAULT_EGRESS_MODE.equalsIgnoreCase(egress) && hasNetAdminCapAdd()) {
            args.add("--cap-add=NET_ADMIN");
        }

        args.add(image.trim());
        return args;
    }

    private void validate() {
        if (isBlank(containerName) || !CONTAINER_NAME_PATTERN.matcher(containerName).matches()) {
            throw new IllegalArgumentException("应用容器名称非法");
        }
        if (isBlank(image)) {
            throw new IllegalArgumentException("应用运行时镜像不能为空");
        }
        if (isBlank(appId)) {
            throw new IllegalArgumentException("应用 ID 不能为空");
        }
        if (isBlank(userId)) {
            throw new IllegalArgumentException("用户 ID 不能为空");
        }
        if (isBlank(kind) || !KIND_PATTERN.matcher(kind).matches()) {
            throw new IllegalArgumentException("容器类型非法");
        }
        if (appRoot == null) {
            throw new IllegalArgumentException("应用目录不能为空");
        }
        if (hostPort == null || hostPort < 1 || hostPort > 65535) {
            throw new IllegalArgumentException("预览端口必须在 1-65535 之间");
        }
        if (containerPort < 1 || containerPort > 65535) {
            throw new IllegalArgumentException("容器端口必须在 1-65535 之间");
        }
        if (memoryMb <= 0) {
            throw new IllegalArgumentException("内存限制必须大于 0");
        }
        if (Double.isNaN(cpuCount) || Double.isInfinite(cpuCount) || cpuCount <= 0) {
            throw new IllegalArgumentException("CPU 限制必须大于 0");
        }
        if (pidsLimit <= 0) {
            throw new IllegalArgumentException("进程数限制必须大于 0");
        }
    }

    private boolean hasNetAdminCapAdd() {
        if (capAdd == null || capAdd.isEmpty()) {
            return false;
        }
        for (String capability : capAdd) {
            if (capability != null && NET_ADMIN.equalsIgnoreCase(capability.trim())) {
                return true;
            }
        }
        return false;
    }

    private static String formatCpu(double cpuCount) {
        if (cpuCount == Math.rint(cpuCount) && Math.abs(cpuCount) < 1_000_000_000d) {
            return String.valueOf((long) cpuCount);
        }
        return BigDecimal.valueOf(cpuCount).stripTrailingZeros().toPlainString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
