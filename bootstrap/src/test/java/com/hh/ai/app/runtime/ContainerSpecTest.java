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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContainerSpecTest {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    @TempDir
    Path tempDir;

    private Path appRoot() {
        return tempDir.resolve("workspace").resolve("user-1").resolve("app-1").toAbsolutePath().normalize();
    }

    private ContainerSpec.ContainerSpecBuilder baseBuilder() {
        return ContainerSpec.builder()
                .containerName("hh-app-app-1")
                .image("hh-coder-app-runtime:local")
                .appId("app-1")
                .userId("user-1")
                .hostPort(20001)
                .appRoot(appRoot())
                .nodeModulesVolume("hh-app-app-1-modules");
    }

    @Test
    void builderDefaultsMatchPlan() {
        ContainerSpec spec = new ContainerSpec();

        assertThat(spec.getContainerPort()).isEqualTo(5173);
        assertThat(spec.getMemoryMb()).isEqualTo(2048);
        assertThat(spec.getCpuCount()).isEqualTo(2.0d);
        assertThat(spec.getPidsLimit()).isEqualTo(1024);
        assertThat(spec.getEgressMode()).isEqualTo("public");
        assertThat(spec.getExtraEnv()).isEmpty();
        assertThat(spec.getCapAdd()).isEmpty();
        assertThat(spec.getHostPort()).isNull();
        assertThat(spec.getHmrPort()).isNull();
        assertThat(spec.isHmrEnabled()).isTrue();
        assertThat(spec.getKind()).isEqualTo("app");
    }

    @Test
    void npmCacheVolumeIsMountedIntoTheNodeHomeCache() {
        ContainerSpec spec = baseBuilder()
                .npmCacheVolume("hh-npm-cache")
                .build();

        List<String> args = spec.toDockerArgs();
        int mountIndex = args.indexOf("hh-npm-cache:/home/node/.npm");
        assertThat(mountIndex).isPositive();
        assertThat(args.get(mountIndex - 1)).isEqualTo("-v");
    }

    @Test
    void toDockerRunArgsGeneratesFullManagedRunCommand() {
        ContainerSpec spec = baseBuilder()
                .hmrPort(20001)
                .capAdd(List.of("NET_ADMIN"))
                .build();

        String root = appRoot().toString();
        List<String> expected = List.of(
                "docker", "run", "-d", "--init",
                "--name", "hh-app-app-1",
                "--label", "hh.app.managed=true",
                "--label", "hh.app.id=app-1",
                "--label", "hh.app.user=user-1",
                "--label", "hh.app.kind=app",
                "-p", "127.0.0.1:20001:5173",
                "-v", root + ":/app",
                "-v", "hh-app-app-1-modules:/app/node_modules",
                "-e", "VITE_HMR_PORT=20001",
                "-e", "HH_PREVIEW_HMR=on",
                "-e", "APP_PORT=5173",
                "-e", "HH_EGRESS_MODE=public",
                "--memory", "2048m",
                "--cpus", "2",
                "--pids-limit", "1024",
                "--cap-add=NET_ADMIN",
                "hh-coder-app-runtime:local");

        assertThat(spec.toDockerRunArgs()).containsExactlyElementsOf(expected);
        assertThat(spec.toDockerArgs()).containsExactlyElementsOf(expected.subList(1, expected.size()));
    }

    @Test
    void disabledHmrBlanksClientPortAndInjectsOffFlag() {
        ContainerSpec spec = baseBuilder()
                .hmrPort(20001)
                .hmrEnabled(false)
                .build();

        List<String> args = spec.toDockerArgs();

        assertThat(args).containsSubsequence("-e", "VITE_HMR_PORT=", "-e", "HH_PREVIEW_HMR=off");
        assertThat(args).doesNotContain("VITE_HMR_PORT=20001", "HH_PREVIEW_HMR=on");
    }

    @Test
    void kindLabelDefaultsToAppAndFollowsManagedLabelsBeforePortMapping() {
        List<String> args = baseBuilder().build().toDockerArgs();

        assertThat(args.subList(0, 15)).containsExactly(
                "run", "-d", "--init",
                "--name", "hh-app-app-1",
                "--label", "hh.app.managed=true",
                "--label", "hh.app.id=app-1",
                "--label", "hh.app.user=user-1",
                "--label", "hh.app.kind=app",
                "-p", "127.0.0.1:20001:5173");
        assertThat(args.stream().filter("--label"::equals).count()).isEqualTo(4L);
        assertThat(args.indexOf("-p")).isEqualTo(args.indexOf("hh.app.kind=app") + 1);
        assertThat(args).doesNotContain("hh.app.kind=template-preview");
    }

    @Test
    void templatePreviewKindIsRenderedInManagedLabels() {
        ContainerSpec spec = ContainerSpec.builder()
                .containerName("hh-tpl-123456789")
                .image("hh-coder-app-runtime:local")
                .appId("123456789")
                .userId("user-1")
                .kind("template-preview")
                .hostPort(20999)
                .appRoot(tempDir.resolve("workspace").resolve("_template_previews")
                        .resolve("123456789").resolve("output"))
                .nodeModulesVolume("hh-tpl-123456789-modules")
                .build();

        List<String> args = spec.toDockerArgs();

        assertThat(args).containsSubsequence(
                "--label", "hh.app.managed=true",
                "--label", "hh.app.id=123456789",
                "--label", "hh.app.user=user-1",
                "--label", "hh.app.kind=template-preview",
                "-p", "127.0.0.1:20999:5173");
        assertThat(args).containsSubsequence("-v", "hh-tpl-123456789-modules:/app/node_modules");
        assertThat(args.indexOf("-p")).isEqualTo(args.indexOf("hh.app.kind=template-preview") + 1);
    }

    @Test
    void invalidKindIsRejectedAndValidKindsAreAccepted() {
        for (String invalid : new String[] {null, "", "   ", "App", "APP", "template_preview",
                "1app", "-app", "app preview", "app.preview", "app/preview", "模板"}) {
            assertThatThrownBy(() -> baseBuilder().kind(invalid).build().toDockerRunArgs())
                    .as("kind=%s", invalid)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("容器类型非法");
        }
        for (String valid : new String[] {"app", "template-preview", "a", "a-b-c", "batch2"}) {
            List<String> args = baseBuilder().kind(valid).build().toDockerRunArgs();
            assertThat(args).as("kind=%s", valid).containsSubsequence("--label", "hh.app.kind=" + valid);
        }
    }

    @Test
    void hmrPortFallsBackToHostPortAndCanBeOverridden() {
        List<String> defaultArgs = baseBuilder().build().toDockerRunArgs();
        assertThat(defaultArgs).containsSubsequence("-e", "VITE_HMR_PORT=20001");

        List<String> customArgs = baseBuilder().hostPort(20002).hmrPort(25565).build().toDockerRunArgs();
        assertThat(customArgs).containsSubsequence("-p", "127.0.0.1:20002:5173");
        assertThat(customArgs).containsSubsequence("-e", "VITE_HMR_PORT=25565");
        assertThat(customArgs).containsSubsequence("-e", "APP_PORT=5173", "-e", "HH_EGRESS_MODE=public");
    }

    @Test
    void customContainerPortAppearsInPortMappingAndAppPort() {
        List<String> args = baseBuilder().containerPort(8080).build().toDockerRunArgs();

        assertThat(args).containsSubsequence("-p", "127.0.0.1:20001:8080");
        assertThat(args).containsSubsequence("-e", "APP_PORT=8080");
    }

    @Test
    void extraEnvIsEscapedAsSeparateArgsAndSortedDeterministically() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("Z_NODE_ENV", "production");
        env.put("A_NPM_CONFIG_REGISTRY", "https://registry.npmmirror.com");
        ContainerSpec spec = baseBuilder().extraEnv(env).build();

        List<String> args = spec.toDockerRunArgs();

        assertThat(args).containsSubsequence(
                "-e", "HH_EGRESS_MODE=public",
                "-e", "A_NPM_CONFIG_REGISTRY=https://registry.npmmirror.com",
                "-e", "Z_NODE_ENV=production",
                "--memory", "2048m");
        // 值中的空格/特殊字符作为独立 argv 传入，不经过 shell
        Map<String, String> spaced = new LinkedHashMap<>();
        spaced.put("GREETING", "hello world; rm -rf /");
        List<String> spacedArgs = baseBuilder().extraEnv(spaced).build().toDockerRunArgs();
        assertThat(spacedArgs).contains("-e", "GREETING=hello world; rm -rf /");
    }

    @Test
    void capAddNetAdminOnlyWhenEgressModeIsPublic() {
        List<String> publicArgs = baseBuilder().egressMode("public").capAdd(List.of("NET_ADMIN")).build()
                .toDockerRunArgs();
        assertThat(publicArgs).contains("--cap-add=NET_ADMIN");

        List<String> allowlistArgs = baseBuilder().egressMode("allowlist").capAdd(List.of("NET_ADMIN")).build()
                .toDockerRunArgs();
        assertThat(allowlistArgs).doesNotContain("--cap-add=NET_ADMIN");
        assertThat(allowlistArgs).containsSubsequence("-e", "HH_EGRESS_MODE=allowlist");

        List<String> noCapArgs = baseBuilder().egressMode("public").capAdd(List.of()).build().toDockerRunArgs();
        assertThat(noCapArgs).noneMatch(arg -> arg.startsWith("--cap-add"));

        // 仅 NET_ADMIN 生效；大小写不敏感
        List<String> lowerNetAdmin = baseBuilder().egressMode("public").capAdd(List.of("net_admin")).build()
                .toDockerRunArgs();
        assertThat(lowerNetAdmin).contains("--cap-add=NET_ADMIN");

        List<String> otherCap = baseBuilder().egressMode("public").capAdd(List.of("SYS_PTRACE", "NET_RAW")).build()
                .toDockerRunArgs();
        assertThat(otherCap).noneMatch(arg -> arg.startsWith("--cap-add"));
    }

    @Test
    void doesNotMountDockerSocketOrSensitiveHostDirectories() {
        List<String> args = baseBuilder().capAdd(List.of("NET_ADMIN")).build().toDockerRunArgs();

        assertThat(args).noneMatch(arg -> arg.contains("docker.sock"));
        assertThat(args).noneMatch(arg -> arg.contains(".skills-cache"));
        assertThat(args).noneMatch(arg -> arg.contains("_app_versions"));
        assertThat(args.stream().filter("-v"::equals).count()).isEqualTo(2L);
        assertThat(args.stream().filter("--privileged"::equals).count()).isZero();
        assertThat(args.stream().filter("--network"::equals).count()).isZero();
        // 镜像必须是最后一个参数
        assertThat(args.get(args.size() - 1)).isEqualTo("hh-coder-app-runtime:local");
    }

    @Test
    void blankNodeModulesVolumeSkipsVolumeMount() {
        List<String> args = baseBuilder().nodeModulesVolume("  ").build().toDockerRunArgs();

        assertThat(args.stream().filter("-v"::equals).count()).isEqualTo(1L);
        assertThat(args).contains("-v", appRoot().toString() + ":/app");
        assertThat(args).noneMatch(arg -> arg.contains(":/app/node_modules"));
    }

    @Test
    void customDockerCommandReplacesFirstArgument() {
        ContainerSpec spec = baseBuilder().build();

        List<String> args = spec.toDockerRunArgs("C:/Tools/docker.exe");
        assertThat(args.get(0)).isEqualTo("C:/Tools/docker.exe");
        assertThat(args.get(1)).isEqualTo("run");
        assertThat(args.get(2)).isEqualTo("-d");

        assertThat(spec.toDockerRunArgs("  ").get(0)).isEqualTo("docker");
    }

    @Test
    void resourceLimitsAreRendered() {
        List<String> args = baseBuilder().memoryMb(4096).cpuCount(1.5).pidsLimit(512).build().toDockerRunArgs();

        assertThat(args).containsSubsequence("--memory", "4096m");
        assertThat(args).containsSubsequence("--cpus", "1.5");
        assertThat(args).containsSubsequence("--pids-limit", "512");
    }

    @Test
    void windowsAbsoluteAppRootIsPassedToBindMountAsIs() {
        if (!WINDOWS) {
            return;
        }
        ContainerSpec spec = baseBuilder().appRoot(Path.of("D:\\orca\\hh_coder\\workspace\\user-1\\app-1")).build();

        List<String> args = spec.toDockerRunArgs();
        assertThat(args).contains("-v", "D:\\orca\\hh_coder\\workspace\\user-1\\app-1:/app");
    }

    @Test
    void invalidSpecificationsAreRejected() {
        assertThatThrownBy(() -> baseBuilder().containerName("").build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("容器名称");
        assertThatThrownBy(() -> baseBuilder().containerName("-evil").build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().containerName("bad name").build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().image(" ").build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("镜像");
        assertThatThrownBy(() -> baseBuilder().appId("").build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().userId(null).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().appRoot(null).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().hostPort(null).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().hostPort(0).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().hostPort(70000).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().containerPort(0).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().memoryMb(0).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().cpuCount(0.0).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> baseBuilder().pidsLimit(0).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
        Map<String, String> badEnv = new LinkedHashMap<>();
        badEnv.put("BAD KEY", "x");
        assertThatThrownBy(() -> baseBuilder().extraEnv(badEnv).build().toDockerRunArgs())
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void lombokAccessorsRoundTrip() {
        ContainerSpec spec = new ContainerSpec();
        spec.setContainerName("hh-app-x");
        spec.setImage("img:1");
        spec.setAppId("x");
        spec.setUserId("u");
        spec.setHostPort(20010);
        spec.setAppRoot(appRoot());
        spec.setHmrPort(20011);
        spec.setKind("template-preview");
        spec.setExtraEnv(new LinkedHashMap<>(Map.of("K", "V")));
        spec.setCapAdd(List.of("NET_ADMIN"));

        assertThat(spec.getContainerName()).isEqualTo("hh-app-x");
        assertThat(spec.getHostPort()).isEqualTo(20010);
        assertThat(spec.getHmrPort()).isEqualTo(20011);
        assertThat(spec.getKind()).isEqualTo("template-preview");
        assertThat(spec.toDockerArgs()).containsSubsequence("--label", "hh.app.kind=template-preview");
        assertThat(spec.toDockerArgs()).containsSubsequence("-e", "VITE_HMR_PORT=20011");
    }
}
