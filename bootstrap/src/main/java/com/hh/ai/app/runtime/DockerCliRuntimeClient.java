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

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 基于本机 Docker CLI 的应用运行时客户端。
 *
 * <p>通过 {@link ProcessRunner} 调用 {@code docker}（命令可由 {@code hh.app.docker-command} 配置），
 * 不依赖 Docker Java SDK；所有错误消息经 {@link #sanitizeOutput(String)} 脱敏。</p>
 */
@Slf4j
@Component
public class DockerCliRuntimeClient implements AppRuntimeClient {

    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CONTROL_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration DEFAULT_TOOL_TIMEOUT = Duration.ofSeconds(120);
    private static final Duration DEFAULT_START_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_ERROR_OUTPUT_CHARS = 500;

    private static final Pattern CONTAINER_NAME_PATTERN = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.-]*");
    private static final Pattern CONTAINER_ID_PATTERN = Pattern.compile("[0-9a-f]{12,64}");

    private final AppProperties properties;
    private final ProcessRunner processRunner;

    /**
     * 唯一构造器：Spring 自动注入 {@link AppProperties}（单构造器无需 @Autowired）。
     *
     * @param properties 应用工坊配置
     */
    public DockerCliRuntimeClient(AppProperties properties) {
        this.properties = properties == null ? new AppProperties() : properties;
        this.processRunner = new ProcessRunner();
    }

    @Override
    public boolean dockerAvailable() {
        ProcessRunner.ProcessResult result = runDocker(
                List.of("info", "--format", "{{.ServerVersion}}"), PROBE_TIMEOUT);
        return result.ok() && !result.output().isBlank();
    }

    @Override
    public boolean containerExists(String containerName) {
        if (!isValidContainerName(containerName)) {
            return false;
        }
        ProcessRunner.ProcessResult result = runDocker(
                List.of("container", "inspect", "--format", "{{.Name}}", containerName), PROBE_TIMEOUT);
        return result.ok() && !lastLine(result.output()).isEmpty();
    }

    @Override
    public boolean isRunning(String containerName) {
        if (!isValidContainerName(containerName)) {
            return false;
        }
        ProcessRunner.ProcessResult result = runDocker(
                List.of("container", "inspect", "--format", "{{.State.Running}}", containerName), PROBE_TIMEOUT);
        return result.ok() && "true".equalsIgnoreCase(lastLine(result.output()));
    }

    @Override
    public String containerId(String containerName) {
        if (!isValidContainerName(containerName)) {
            return null;
        }
        ProcessRunner.ProcessResult result = runDocker(
                List.of("container", "inspect", "--format", "{{.Id}}", containerName), PROBE_TIMEOUT);
        if (!result.ok()) {
            return null;
        }
        String candidate = lastLine(result.output());
        return CONTAINER_ID_PATTERN.matcher(candidate).matches() ? candidate : null;
    }

    @Override
    public void startContainer(String containerName) {
        requireContainerName(containerName, "启动");
        ProcessRunner.ProcessResult result = runDocker(List.of("start", containerName), startTimeout());
        if (!result.ok()) {
            throw new ServiceException(describeFailure("启动应用容器", result));
        }
        log.debug("Started app container {}", containerName);
    }

    @Override
    public void stopContainer(String containerName) {
        if (!isValidContainerName(containerName) || !containerExists(containerName)) {
            log.debug("Skip stopping absent app container {}", containerName);
            return;
        }
        ProcessRunner.ProcessResult result = runDocker(List.of("stop", containerName), CONTROL_TIMEOUT);
        if (!result.ok() && !isNoSuchContainer(result.output()) && containerExists(containerName)) {
            throw new ServiceException(describeFailure("停止应用容器", result));
        }
        log.debug("Stopped app container {}", containerName);
    }

    @Override
    public void removeContainer(String containerName) {
        if (!isValidContainerName(containerName)) {
            return;
        }
        if (!containerExists(containerName)) {
            log.debug("Skip removing absent app container {}", containerName);
            return;
        }
        ProcessRunner.ProcessResult result = runDocker(List.of("rm", "-f", containerName), CONTROL_TIMEOUT);
        if (!result.ok() && containerExists(containerName)) {
            throw new ServiceException(describeFailure("删除应用容器", result));
        }
        log.debug("Removed app container {}", containerName);
    }

    @Override
    public void removeVolume(String volumeName) {
        if (!isValidContainerName(volumeName)) {
            return;
        }
        ProcessRunner.ProcessResult result = runDocker(List.of("volume", "rm", "-f", volumeName), CONTROL_TIMEOUT);
        if (!result.ok()) {
            String output = result.output();
            String lower = output == null ? "" : output.toLowerCase(Locale.ROOT);
            if (!lower.contains("no such volume")) {
                throw new ServiceException(describeFailure("删除应用依赖卷", result));
            }
        }
        log.debug("Removed app volume {}", volumeName);
    }

    @Override
    public void restartContainer(String containerName) {
        requireContainerName(containerName, "重启");
        ProcessRunner.ProcessResult result = runDocker(List.of("restart", containerName), startTimeout());
        if (!result.ok()) {
            throw new ServiceException(describeFailure("重启应用容器", result));
        }
        log.debug("Restarted app container {}", containerName);
    }

    @Override
    public List<String> listManagedContainers() {
        return listManagedContainers(null);
    }

    @Override
    public List<String> listManagedContainers(String kind) {
        List<String> dockerArgs = new ArrayList<>();
        dockerArgs.add("ps");
        dockerArgs.add("-a");
        dockerArgs.add("--filter");
        dockerArgs.add("label=hh.app.managed=true");
        if (!isBlank(kind)) {
            dockerArgs.add("--filter");
            dockerArgs.add("label=hh.app.kind=" + kind.trim());
        }
        dockerArgs.add("--format");
        dockerArgs.add("{{.Names}}");
        ProcessRunner.ProcessResult result = runDocker(dockerArgs, PROBE_TIMEOUT);
        if (!result.ok()) {
            log.warn("Failed to list managed app containers: {}", sanitizeOutput(result.output()));
            return List.of();
        }
        List<String> names = new ArrayList<>();
        for (String line : result.output().split("\\R")) {
            String name = line.trim();
            if (name.isEmpty() || names.contains(name)) {
                continue;
            }
            if (CONTAINER_NAME_PATTERN.matcher(name).matches()) {
                names.add(name);
            }
        }
        return names;
    }

    @Override
    public String createContainer(ContainerSpec spec) {
        if (spec == null) {
            throw new ServiceException("应用容器配置不能为空");
        }
        String name = spec.getContainerName();
        if (!isValidContainerName(name)) {
            throw new ServiceException("应用容器名称非法");
        }
        if (containerExists(name)) {
            removeContainer(name);
            if (containerExists(name)) {
                throw new ServiceException("清理同名应用容器失败");
            }
        }
        List<String> args;
        try {
            args = spec.toDockerRunArgs(dockerCommand());
        } catch (IllegalArgumentException ex) {
            throw new ServiceException("应用容器配置非法：" + ex.getMessage());
        }
        ProcessRunner.ProcessResult result = processRunner.run(args, startTimeout());
        if (!result.ok()) {
            String message = describeFailure("启动应用容器", result);
            log.warn("Failed to create app container {}: {}", name, sanitizeOutput(result.output()));
            throw new ServiceException(message);
        }
        String containerId = findContainerId(result.output());
        if (containerId == null) {
            containerId = containerId(name);
        }
        if (containerId == null || containerId.isBlank()) {
            throw new ServiceException("应用容器启动后未获取到容器 ID");
        }
        log.info("Created app container {} ({})", name, containerId);
        return containerId;
    }

    @Override
    public ExecResult exec(String containerName, List<String> command, Duration timeout) {
        if (!isValidContainerName(containerName) || command == null || command.isEmpty()) {
            return ExecResult.of(-1, "应用容器或执行命令不能为空", 0L);
        }
        List<String> args = new ArrayList<>(command.size() + 2);
        args.add("exec");
        args.add(containerName);
        for (String part : command) {
            if (part != null) {
                args.add(part);
            }
        }
        Duration effectiveTimeout = positiveOrDefault(timeout, toolTimeout());
        ProcessRunner.ProcessResult result = runDocker(args, effectiveTimeout);
        return result.toExecResult();
    }

    @Override
    public boolean copyFromContainer(String containerName, String containerPath, Path hostPath) {
        if (!isValidContainerName(containerName) || isBlank(containerPath) || hostPath == null) {
            return false;
        }
        Path target = hostPath.toAbsolutePath().normalize();
        Path parent = target.getParent();
        Path staging = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            staging = target.resolveSibling(target.getFileName().toString()
                    + ".hh-cp-" + UUID.randomUUID().toString().substring(0, 8));
            ProcessRunner.ProcessResult result = runDocker(
                    List.of("cp", containerName + ":" + containerPath, staging.toString()), CONTROL_TIMEOUT);
            if (!result.ok()) {
                log.warn("Failed to copy {} from container {}: {}",
                        containerPath, containerName, sanitizeOutput(result.output()));
                return false;
            }
            if (!Files.exists(staging, LinkOption.NOFOLLOW_LINKS)) {
                log.warn("Docker cp reported success but staging path is missing: {}", staging.getFileName());
                return false;
            }
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                deleteRecursively(target);
            }
            Files.move(staging, target, StandardCopyOption.REPLACE_EXISTING);
            staging = null;
            return true;
        } catch (IOException ex) {
            log.warn("Failed to copy {} from container {} locally: {}", containerPath, containerName, ex.getMessage());
            return false;
        } finally {
            if (staging != null) {
                deleteRecursivelyQuietly(staging);
            }
        }
    }

    @Override
    public boolean isPortFree(int port) {
        if (port < 1 || port > 65535) {
            return false;
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            try (ServerSocket socket = new ServerSocket()) {
                socket.setReuseAddress(false);
                socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
                return true;
            } catch (IOException ex) {
                if (attempt == 1) {
                    return false;
                }
            }
        }
        return false;
    }

    /**
     * 脱敏 docker 错误输出：掩码凭据、宿主绝对路径，压缩空白并限长。
     *
     * @param output 原始输出
     * @return 可安全展示/记录的单行文本
     */
    static String sanitizeOutput(String output) {
        if (output == null) {
            return "";
        }
        String text = output
                .replaceAll("(?i)((?:api[_-]?key|access[_-]?token|refresh[_-]?token|token|secret|password|passwd|authorization)"
                        + "\\s*[=:]\\s*)[^\\s,;]+", "$1***")
                .replaceAll("[A-Za-z]:\\\\[^\\s\"']+", "<path>")
                .replaceAll("/(?:home|Users|root)/[^\\s\"']+", "<path>");
        text = text.replaceAll("\\s+", " ").trim();
        if (text.length() > MAX_ERROR_OUTPUT_CHARS) {
            text = text.substring(0, MAX_ERROR_OUTPUT_CHARS) + "...";
        }
        return text;
    }

    private ProcessRunner.ProcessResult runDocker(List<String> dockerArgs, Duration timeout) {
        List<String> command = new ArrayList<>(dockerArgs.size() + 1);
        command.add(dockerCommand());
        command.addAll(dockerArgs);
        return processRunner.run(command, timeout);
    }

    private String dockerCommand() {
        String configured = properties.getDockerCommand();
        return isBlank(configured) ? "docker" : configured.trim();
    }

    private Duration startTimeout() {
        return positiveOrDefault(properties.getContainerStartTimeout(), DEFAULT_START_TIMEOUT);
    }

    private Duration toolTimeout() {
        return positiveOrDefault(properties.getToolTimeout(), DEFAULT_TOOL_TIMEOUT);
    }

    private static Duration positiveOrDefault(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }

    private static String describeFailure(String action, ProcessRunner.ProcessResult result) {
        if (result.timedOut()) {
            return action + "超时";
        }
        String raw = result.output() == null ? "" : result.output();
        String lower = raw.toLowerCase(Locale.ROOT);
        if (lower.contains("port is already allocated") || lower.contains("address already in use")
                || lower.contains("ports are not available")) {
            return "预览端口已被占用";
        }
        String detail = sanitizeOutput(raw);
        if (lower.contains("no such image") || lower.contains("unable to find image")
                || lower.contains("pull access denied") || lower.contains("manifest unknown")
                || lower.contains("repository does not exist")) {
            return "应用运行时镜像不存在或无法获取" + (detail.isEmpty() ? "" : "：" + detail);
        }
        if (lower.contains("cannot connect to the docker daemon") || lower.contains("error during connect")
                || lower.contains("is the docker daemon running") || lower.contains("failed to connect to the docker api")) {
            return "Docker 服务不可用";
        }
        if (lower.contains("no such container") || lower.contains("no such object")) {
            return action + "失败：应用容器不存在";
        }
        if (detail.isEmpty()) {
            return action + "失败（退出码 " + result.exitCode() + "）";
        }
        return action + "失败：" + detail;
    }

    private static boolean isNoSuchContainer(String output) {
        if (output == null) {
            return false;
        }
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("no such container") || lower.contains("no such object");
    }

    private static String findContainerId(String output) {
        if (output == null) {
            return null;
        }
        String[] lines = output.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (CONTAINER_ID_PATTERN.matcher(line).matches()) {
                return line;
            }
        }
        return null;
    }

    private static String lastLine(String output) {
        if (output == null) {
            return "";
        }
        String[] lines = output.split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.isEmpty()) {
                return line;
            }
        }
        return "";
    }

    private void requireContainerName(String containerName, String action) {
        if (!isValidContainerName(containerName)) {
            throw new ServiceException("应用容器名称非法，无法" + action);
        }
    }

    private static boolean isValidContainerName(String containerName) {
        return !isBlank(containerName) && CONTAINER_NAME_PATTERN.matcher(containerName).matches();
    }

    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (var children = Files.list(path)) {
                for (Path child : children.toList()) {
                    deleteRecursively(child);
                }
            }
        }
        Files.deleteIfExists(path);
    }

    private static void deleteRecursivelyQuietly(Path path) {
        try {
            deleteRecursively(path);
        } catch (IOException ex) {
            log.debug("Failed to clean path {}: {}", path.getFileName(), ex.getMessage());
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
