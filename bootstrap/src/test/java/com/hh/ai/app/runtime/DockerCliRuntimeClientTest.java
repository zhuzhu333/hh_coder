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
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.framework.exception.ServiceException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * {@link DockerCliRuntimeClient} 行为测试。
 *
 * <p>纯逻辑（脱敏/错误映射/参数校验）始终运行；依赖真实 Docker 的用例在 Docker 不可用或
 * 缺少测试镜像时通过 JUnit Assumptions 自动跳过，不会让普通 {@code mvn test} 失败。</p>
 */
class DockerCliRuntimeClientTest {

    private static final String TEST_IMAGE = "redis:7-alpine";
    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    @TempDir
    Path tempDir;

    private final AppProperties properties = new AppProperties();
    private final DockerCliRuntimeClient client = new DockerCliRuntimeClient(properties);

    // ------------------------------------------------------------------
    // 纯逻辑测试（不依赖 Docker）
    // ------------------------------------------------------------------

    @Test
    void sanitizeOutputRedactsCredentialsAndHostPaths() {
        String raw = "Error: C:\\Users\\alice\\secret\\token.txt token=abc123 "
                + "password: hunter2 api_key=sk-xyz /home/alice/private/file Authorization: Bearer-999";

        String sanitized = DockerCliRuntimeClient.sanitizeOutput(raw);

        assertThat(sanitized).doesNotContain("alice").doesNotContain("abc123")
                .doesNotContain("hunter2").doesNotContain("sk-xyz").doesNotContain("Bearer-999");
        assertThat(sanitized).contains("<path>").contains("token=***");
        assertThat(DockerCliRuntimeClient.sanitizeOutput(null)).isEmpty();
        assertThat(DockerCliRuntimeClient.sanitizeOutput("  a   b\n c ")).isEqualTo("a b c");
    }

    @Test
    void sanitizeOutputTruncatesLongText() {
        String sanitized = DockerCliRuntimeClient.sanitizeOutput("x".repeat(5000));

        assertThat(sanitized).endsWith("...");
        assertThat(sanitized.length()).isLessThanOrEqualTo(503);
    }

    @Test
    void createContainerRejectsMissingOrInvalidSpecWithoutRunningDocker() {
        assertThatThrownBy(() -> client.createContainer(null))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("配置不能为空");

        assertThatThrownBy(() -> client.createContainer(new ContainerSpec()))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("容器名称非法");

        ContainerSpec invalidImage = ContainerSpec.builder()
                .containerName("hh-app-invalid-" + shortId())
                .image(" ")
                .appId("app")
                .userId("user")
                .hostPort(20001)
                .appRoot(tempDir)
                .build();
        assertThatThrownBy(() -> client.createContainer(invalidImage))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("应用容器配置非法");
    }

    @Test
    void invalidContainerNamesAreRejectedOrReturnedAsAbsent() {
        assertThat(client.containerExists("-evil")).isFalse();
        assertThat(client.isRunning("bad name")).isFalse();
        assertThat(client.containerId("")).isNull();
        assertThat(client.containerExists(null)).isFalse();

        assertThatThrownBy(() -> client.startContainer("-evil"))
                .isInstanceOf(ServiceException.class).hasMessageContaining("容器名称非法");
        assertThatThrownBy(() -> client.restartContainer("bad name"))
                .isInstanceOf(ServiceException.class).hasMessageContaining("容器名称非法");

        // 非法名字的幂等操作不抛异常
        client.stopContainer("-evil");
        client.removeContainer("-evil");
        client.removeVolume("-evil");
        client.removeVolume(null);

        ExecResult execResult = client.exec("-evil", List.of("echo", "x"), Duration.ofSeconds(1));
        assertThat(execResult.ok()).isFalse();
        assertThat(execResult.exitCode()).isEqualTo(-1);
        assertThat(client.copyFromContainer("-evil", "/etc/hostname", tempDir.resolve("x.txt"))).isFalse();
    }

    @Test
    void isPortFreeRejectsOutOfRangePortsAndDetectsOpenPort() throws Exception {
        assertThat(client.isPortFree(-1)).isFalse();
        assertThat(client.isPortFree(0)).isFalse();
        assertThat(client.isPortFree(70000)).isFalse();

        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            int boundPort = socket.getLocalPort();
            assertThat(client.isPortFree(boundPort)).isFalse();
        }
        // 关闭后应恢复空闲（取一个新的临时端口，避免 TIME_WAIT/竞争影响）
        int freePort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            freePort = probe.getLocalPort();
        }
        assertThat(client.isPortFree(freePort)).isTrue();
    }

    @Test
    void listManagedContainersByKindBuildsFilterAndParsesNames() throws Exception {
        FakeDocker fakeDocker = writeFakeDocker(
                "hh-tpl-111111111111\nhh-app-222222222222\nhh-app-222222222222\nbad name\n-evil\n", 0);
        AppProperties fakeProperties = new AppProperties();
        fakeProperties.setDockerCommand(fakeDocker.script().toString());
        DockerCliRuntimeClient fakeClient = new DockerCliRuntimeClient(fakeProperties);

        List<String> templates = fakeClient.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND);

        // 仅保留合法容器名，去重且保持出现顺序
        assertThat(templates).containsExactly("hh-tpl-111111111111", "hh-app-222222222222");
        assertThat(fakeDocker.args()).isEqualTo("ps -a --filter label=hh.app.managed=true"
                + " --filter label=hh.app.kind=template-preview --format {{.Names}}");

        // 无参 / null / 空白 kind 都不追加类型过滤，兼容既有调用
        assertThat(fakeClient.listManagedContainers())
                .containsExactly("hh-tpl-111111111111", "hh-app-222222222222");
        assertThat(fakeDocker.args()).isEqualTo("ps -a --filter label=hh.app.managed=true --format {{.Names}}");

        fakeClient.listManagedContainers(null);
        assertThat(fakeDocker.args()).isEqualTo("ps -a --filter label=hh.app.managed=true --format {{.Names}}");

        fakeClient.listManagedContainers("   ");
        assertThat(fakeDocker.args()).isEqualTo("ps -a --filter label=hh.app.managed=true --format {{.Names}}");

        fakeClient.listManagedContainers("  app  ");
        assertThat(fakeDocker.args()).isEqualTo("ps -a --filter label=hh.app.managed=true"
                + " --filter label=hh.app.kind=app --format {{.Names}}");
    }

    @Test
    void listManagedContainersByKindReturnsEmptyWhenDockerFails() throws Exception {
        FakeDocker fakeDocker = writeFakeDocker("", 1);
        AppProperties fakeProperties = new AppProperties();
        fakeProperties.setDockerCommand(fakeDocker.script().toString());
        DockerCliRuntimeClient fakeClient = new DockerCliRuntimeClient(fakeProperties);

        assertThat(fakeClient.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).isEmpty();
        assertThat(fakeDocker.args()).isEqualTo("ps -a --filter label=hh.app.managed=true"
                + " --filter label=hh.app.kind=template-preview --format {{.Names}}");
    }

    // ------------------------------------------------------------------
    // 真实 Docker 测试（无 Docker 时自动跳过）
    // ------------------------------------------------------------------

    @Test
    void dockerAvailableAndManagedContainerListingWork() {
        Assumptions.assumeTrue(client.dockerAvailable(), "Docker daemon is not available");

        assertThat(client.dockerAvailable()).isTrue();
        List<String> managed = client.listManagedContainers();
        assertThat(managed).isNotNull();
        assertThat(managed).allSatisfy(name -> assertThat(name).isNotBlank());

        String missing = "hh-app-missing-" + shortId();
        assertThat(client.containerExists(missing)).isFalse();
        assertThat(client.isRunning(missing)).isFalse();
        assertThat(client.containerId(missing)).isNull();

        // 不存在时 stop/remove 幂等不抛；start/restart 抛 ServiceException
        client.stopContainer(missing);
        client.removeContainer(missing);
        assertThatThrownBy(() -> client.startContainer(missing))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("启动应用容器失败");
        assertThatThrownBy(() -> client.restartContainer(missing))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("重启应用容器失败");

        ExecResult exec = client.exec(missing, List.of("sh", "-lc", "echo x"), Duration.ofSeconds(10));
        assertThat(exec.ok()).isFalse();
        assertThat(exec.timedOut()).isFalse();
        assertThat(exec.exitCode()).isNotZero();

        assertThat(client.copyFromContainer(missing, "/etc/hostname", tempDir.resolve("missing-host.txt"))).isFalse();
    }

    @Test
    void realContainerLifecycleMountsPortsCapabilitiesAndExec() throws Exception {
        Assumptions.assumeTrue(client.dockerAvailable(), "Docker daemon is not available");
        Assumptions.assumeTrue(imageAvailable(TEST_IMAGE), "Test image " + TEST_IMAGE + " is not available locally");

        String suffix = shortId();
        String name = "hh-app-it-" + suffix;
        String volume = name + "-modules";
        int hostPort = findFreePreviewPort(client);

        Path appRoot = Files.createDirectories(tempDir.resolve("app-root"));
        Files.writeString(appRoot.resolve("hello.txt"), "hello-from-host", StandardCharsets.UTF_8);
        Files.createDirectories(appRoot.resolve("src"));
        Files.writeString(appRoot.resolve("src").resolve("note.txt"), "nested-note", StandardCharsets.UTF_8);

        ContainerSpec spec = ContainerSpec.builder()
                .containerName(name)
                .image(TEST_IMAGE)
                .appId("it-" + suffix)
                .userId("user-it")
                .hostPort(hostPort)
                .containerPort(6379)
                .appRoot(appRoot)
                .nodeModulesVolume(volume)
                .memoryMb(256)
                .cpuCount(1.0)
                .pidsLimit(128)
                .hmrPort(hostPort)
                .egressMode("public")
                .capAdd(List.of("NET_ADMIN"))
                .build();

        try {
            // 创建：返回完整容器 ID，容器运行中，受管列表可见
            String containerId = client.createContainer(spec);
            assertThat(containerId).matches("[0-9a-f]{64}");
            assertThat(client.containerExists(name)).isTrue();
            assertThat(client.isRunning(name)).isTrue();
            assertThat(client.containerId(name)).isEqualTo(containerId);
            assertThat(client.listManagedContainers()).contains(name);
            assertThat(client.isPortFree(hostPort)).isFalse();

            // 校验 Docker 实际生效的资源限制 / 标签 / cap-add / 挂载
            String inspect = docker("inspect", "--format",
                    "{{.HostConfig.Memory}}|{{.HostConfig.NanoCpus}}|{{.HostConfig.PidsLimit}}|{{.HostConfig.Init}}"
                            + "|{{json .HostConfig.CapAdd}}|{{json .Config.Labels}}",
                    name);
            assertThat(inspect).contains("268435456|1000000000|128|true|"); // 256m / 1.0 cpu / pids 128 / init
            assertThat(inspect).contains("NET_ADMIN");
            assertThat(inspect).contains("\"hh.app.managed\":\"true\"");
            assertThat(inspect).contains("\"hh.app.id\":\"it-" + suffix + "\"");
            assertThat(inspect).contains("\"hh.app.user\":\"user-it\"");
            assertThat(inspect).contains("\"hh.app.kind\":\"app\"");
            assertThat(client.listManagedContainers(AppConstants.APP_KIND)).contains(name);
            assertThat(client.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND)).doesNotContain(name);

            String mounts = docker("inspect", "--format", "{{json .Mounts}}", name);
            assertThat(mounts).contains("\"Destination\":\"/app\"")
                    .contains("\"Destination\":\"/app/node_modules\"")
                    .doesNotContain("docker.sock")
                    .doesNotContain(".skills-cache");

            // 宿主目录挂载 + 命名卷挂载均可见
            ExecResult hello = client.exec(name, List.of("sh", "-lc", "cat /app/hello.txt"), Duration.ofSeconds(15));
            assertThat(hello.ok()).isTrue();
            assertThat(hello.output()).contains("hello-from-host");

            ExecResult nested = client.exec(name, List.of("sh", "-lc", "cat /app/src/note.txt"), Duration.ofSeconds(15));
            assertThat(nested.ok()).isTrue();
            assertThat(nested.output()).contains("nested-note");

            ExecResult modulesDir = client.exec(name, List.of("sh", "-lc", "test -d /app/node_modules && echo volume-ok"),
                    Duration.ofSeconds(15));
            assertThat(modulesDir.ok()).isTrue();
            assertThat(modulesDir.output()).contains("volume-ok");

            // 非零退出码如实返回
            ExecResult exit7 = client.exec(name, List.of("sh", "-lc", "echo failing && exit 7"), Duration.ofSeconds(15));
            assertThat(exit7.ok()).isFalse();
            assertThat(exit7.exitCode()).isEqualTo(7);
            assertThat(exit7.timedOut()).isFalse();
            assertThat(exit7.output()).contains("failing");

            // 命令超时：强杀 docker exec 客户端并标记 timedOut
            long start = System.currentTimeMillis();
            ExecResult timedOutExec = client.exec(name, List.of("sh", "-lc", "sleep 10"), Duration.ofMillis(500));
            long elapsed = System.currentTimeMillis() - start;
            assertThat(timedOutExec.timedOut()).isTrue();
            assertThat(timedOutExec.ok()).isFalse();
            assertThat(timedOutExec.exitCode()).isEqualTo(-1);
            assertThat(elapsed).isLessThan(8000L);

            // 预览端口映射真实可用：连接宿主 127.0.0.1:{hostPort} 并对 Redis 发 PING
            assertThat(redisPingEventually(hostPort, 10_000L)).isEqualTo("+PONG");

            // 从容器复制文件到宿主机（自动建父目录 + 覆盖已有文件）
            Path copied = tempDir.resolve("artifacts").resolve("copied-hostname.txt");
            assertThat(client.copyFromContainer(name, "/etc/hostname", copied)).isTrue();
            assertThat(copied).isRegularFile();
            String firstContent = Files.readString(copied).trim();
            assertThat(firstContent).isNotBlank();
            assertThat(client.copyFromContainer(name, "/etc/hostname", copied)).isTrue();
            assertThat(Files.readString(copied).trim()).isEqualTo(firstContent);
            assertThat(client.copyFromContainer(name, "/no/such/path.txt", tempDir.resolve("artifacts/missing.txt")))
                    .isFalse();
            assertThat(tempDir.resolve("artifacts/missing.txt")).doesNotExist();

            // 同名容器已存在时先删后建（幂等重建）
            String recreatedId = client.createContainer(spec);
            assertThat(recreatedId).matches("[0-9a-f]{64}");
            assertThat(client.isRunning(name)).isTrue();
            assertThat(client.isPortFree(hostPort)).isFalse();

            // 停止 / 启动 / 重启
            client.stopContainer(name);
            assertThat(client.isRunning(name)).isFalse();
            assertThat(client.containerExists(name)).isTrue();
            client.stopContainer(name); // 已停止时再次 stop 幂等

            client.startContainer(name);
            assertThat(client.isRunning(name)).isTrue();

            client.restartContainer(name);
            assertThat(client.isRunning(name)).isTrue();
            assertThat(redisPingEventually(hostPort, 10_000L)).isEqualTo("+PONG");

            // 强制删除 + 幂等；端口释放
            client.removeContainer(name);
            assertThat(client.containerExists(name)).isFalse();
            assertThat(client.containerId(name)).isNull();
            assertThat(client.isRunning(name)).isFalse();
            client.removeContainer(name);
            client.stopContainer(name);
            assertThat(waitUntilPortFree(hostPort, 5_000L)).isTrue();
        } finally {
            try {
                client.removeContainer(name);
            } catch (RuntimeException ignored) {
                // best effort
            }
            new ProcessRunner().run(
                    List.of(properties.getDockerCommand(), "volume", "rm", "-f", volume), Duration.ofSeconds(15));
        }
    }

    @Test
    void realContainerKindFilterSeparatesTemplatePreviewFromApps() throws Exception {
        Assumptions.assumeTrue(client.dockerAvailable(), "Docker daemon is not available");
        Assumptions.assumeTrue(imageAvailable(TEST_IMAGE), "Test image " + TEST_IMAGE + " is not available locally");

        String suffix = shortId();
        String appName = "hh-app-kind-" + suffix;
        String tplName = "hh-tpl-kind-" + suffix;
        String appVolume = appName + "-modules";
        String tplVolume = tplName + "-modules";
        Path appRoot = Files.createDirectories(tempDir.resolve("kind-filter-root"));

        try {
            client.createContainer(ContainerSpec.builder()
                    .containerName(appName)
                    .image(TEST_IMAGE)
                    .appId("kind-app-" + suffix)
                    .userId("user-kind")
                    .kind(AppConstants.APP_KIND)
                    .hostPort(findFreePreviewPort(client))
                    .containerPort(6379)
                    .appRoot(appRoot)
                    .nodeModulesVolume(appVolume)
                    .memoryMb(128)
                    .cpuCount(0.5)
                    .pidsLimit(64)
                    .build());
            // 应用容器已绑定端口，再分配模板端口必然不同
            int tplPort = findFreePreviewPort(client);
            client.createContainer(ContainerSpec.builder()
                    .containerName(tplName)
                    .image(TEST_IMAGE)
                    .appId("kind-tpl-" + suffix)
                    .userId("user-kind")
                    .kind(AppConstants.TEMPLATE_PREVIEW_KIND)
                    .hostPort(tplPort)
                    .containerPort(6379)
                    .appRoot(appRoot)
                    .nodeModulesVolume(tplVolume)
                    .memoryMb(128)
                    .cpuCount(0.5)
                    .pidsLimit(64)
                    .build());

            assertThat(client.listManagedContainers(AppConstants.TEMPLATE_PREVIEW_KIND))
                    .contains(tplName).doesNotContain(appName);
            assertThat(client.listManagedContainers(AppConstants.APP_KIND))
                    .contains(appName).doesNotContain(tplName);
            assertThat(client.listManagedContainers()).contains(appName, tplName);
            assertThat(client.listManagedContainers(null)).contains(appName, tplName);

            String inspect = docker("inspect", "--format", "{{json .Config.Labels}}", tplName);
            assertThat(inspect).contains("\"hh.app.managed\":\"true\"")
                    .contains("\"hh.app.id\":\"kind-tpl-" + suffix + "\"")
                    .contains("\"hh.app.user\":\"user-kind\"")
                    .contains("\"hh.app.kind\":\"template-preview\"");
        } finally {
            for (String name : List.of(appName, tplName)) {
                try {
                    client.removeContainer(name);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
            for (String volume : List.of(appVolume, tplVolume)) {
                new ProcessRunner().run(
                        List.of(properties.getDockerCommand(), "volume", "rm", "-f", volume), Duration.ofSeconds(15));
            }
        }
    }

    @Test
    void createContainerFailureWithInvalidImageIsReadableAndSanitized() throws Exception {
        Assumptions.assumeTrue(client.dockerAvailable(), "Docker daemon is not available");
        String name = "hh-app-badimg-" + shortId();
        // 非法镜像引用（含空格/大写）会被 docker CLI 立即拒绝，不触发远端拉取
        ContainerSpec spec = ContainerSpec.builder()
                .containerName(name)
                .image("Invalid Image Name")
                .appId("badimg")
                .userId("user-it")
                .hostPort(findFreePreviewPort(client))
                .appRoot(Files.createDirectories(tempDir.resolve("bad-img-app")))
                .nodeModulesVolume(name + "-modules")
                .build();
        try {
            Throwable thrown = catchThrowable(() -> client.createContainer(spec));
            assertThat(thrown).isInstanceOf(ServiceException.class);
            assertThat(thrown.getMessage())
                    .contains("启动应用容器失败")
                    .doesNotContain("C:\\").doesNotContain("D:\\");
            assertThat(client.containerExists(name)).isFalse();
        } finally {
            try {
                client.removeContainer(name);
            } catch (RuntimeException ignored) {
                // best effort
            }
            new ProcessRunner().run(
                    List.of(properties.getDockerCommand(), "volume", "rm", "-f", name + "-modules"),
                    Duration.ofSeconds(15));
        }
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private record FakeDocker(Path script, Path argsFile) {

        String args() throws IOException {
            return Files.readString(argsFile, StandardCharsets.UTF_8).replaceAll("\\s+", " ").trim();
        }
    }

    /**
     * 写入一个假的 docker 可执行脚本：对 {@code ps} 记录收到的参数并输出给定容器名，
     * 其余子命令返回 9。用于在无真实 Docker 时断言过滤参数与解析行为。
     */
    private FakeDocker writeFakeDocker(String output, int exitCode) throws IOException {
        String token = shortId();
        Path argsFile = tempDir.resolve("docker-args-" + token + ".txt");
        List<String> lines = new ArrayList<>();
        for (String line : output.split("\n", -1)) {
            if (!line.isEmpty()) {
                lines.add(line);
            }
        }
        Path script;
        if (WINDOWS) {
            script = tempDir.resolve("fake-docker-" + token + ".cmd");
            StringBuilder sb = new StringBuilder();
            sb.append("@echo off\r\n");
            sb.append("if not \"%1\"==\"ps\" exit /b 9\r\n");
            sb.append("echo %* > \"").append(argsFile.toAbsolutePath()).append("\"\r\n");
            for (String line : lines) {
                sb.append("echo ").append(line).append("\r\n");
            }
            sb.append("exit /b ").append(exitCode).append("\r\n");
            Files.writeString(script, sb.toString(), StandardCharsets.US_ASCII);
        } else {
            script = tempDir.resolve("fake-docker-" + token + ".sh");
            StringBuilder sb = new StringBuilder();
            sb.append("#!/bin/sh\n");
            sb.append("[ \"$1\" = \"ps\" ] || exit 9\n");
            sb.append("printf '%s\\n' \"$@\" > '").append(argsFile.toAbsolutePath()).append("'\n");
            for (String line : lines) {
                sb.append("printf '%s\\n' '").append(line).append("'\n");
            }
            sb.append("exit ").append(exitCode).append("\n");
            Files.writeString(script, sb.toString(), StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
        return new FakeDocker(script, argsFile);
    }

    private boolean imageAvailable(String image) {
        return new ProcessRunner().run(
                List.of(properties.getDockerCommand(), "image", "inspect", image), Duration.ofSeconds(10)).ok();
    }

    private String docker(String... args) {
        List<String> command = new ArrayList<>();
        command.add(properties.getDockerCommand());
        command.addAll(List.of(args));
        ProcessRunner.ProcessResult result = new ProcessRunner().run(command, Duration.ofSeconds(20));
        assertThat(result.ok()).as("docker %s -> %s", String.join(" ", args), result.output()).isTrue();
        return result.output().trim();
    }

    private static int findFreePreviewPort(DockerCliRuntimeClient client) {
        for (int port = 20000; port <= 20999; port++) {
            if (client.isPortFree(port)) {
                return port;
            }
        }
        throw new IllegalStateException("No free preview port in 20000-20999");
    }

    private static boolean waitUntilPortFree(int port, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            try (ServerSocket socket = new ServerSocket()) {
                socket.setReuseAddress(false);
                socket.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
                return true;
            } catch (IOException ex) {
                Thread.sleep(100L);
            }
        }
        return false;
    }

    private static String redisPingEventually(int port, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        String last = null;
        while (System.currentTimeMillis() < deadline) {
            last = redisPing(port);
            if ("+PONG".equals(last)) {
                return last;
            }
            try {
                Thread.sleep(150L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return last;
            }
        }
        return last;
    }

    private static String redisPing(int port) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            out.write("PING\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            return reader.readLine();
        } catch (IOException ex) {
            return null;
        }
    }
}
