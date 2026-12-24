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

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppPropertiesTest {

    @Test
    void defaultsMatchAppStudioPlanSection35() {
        AppProperties properties = new AppProperties();

        assertThat(properties.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(properties.getRuntimeImage()).isEqualTo("hh-coder-app-runtime:local");
        assertThat(properties.getPreviewPortMin()).isEqualTo(20000);
        assertThat(properties.getPreviewPortMax()).isEqualTo(20999);
        assertThat(properties.getPreviewHost()).isEmpty();
        assertThat(properties.getEgressMode()).isEqualTo("public");
        assertThat(properties.getContainerIdleTtl()).isEqualTo(Duration.ofMinutes(30));
        assertThat(properties.getContainerStartTimeout()).isEqualTo(Duration.ofSeconds(60));
        assertThat(properties.getNpmInstallTimeout()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.getMemoryMb()).isEqualTo(2048);
        assertThat(properties.getCpuCount()).isEqualTo(2.0d);
        assertThat(properties.getPidsLimit()).isEqualTo(256);
        assertThat(properties.getRunTimeout()).isEqualTo(Duration.ofMinutes(15));
        assertThat(properties.getMaxRepairRounds()).isEqualTo(3);
        assertThat(properties.getMaxToolCalls()).isEqualTo(120);
        assertThat(properties.getToolTimeout()).isEqualTo(Duration.ofSeconds(120));
        assertThat(properties.getBuildTimeout()).isEqualTo(Duration.ofSeconds(180));
        assertThat(properties.getVersionKeepCount()).isEqualTo(50);
        assertThat(properties.getNpmRegistry()).isEmpty();
        assertThat(properties.getMaxConcurrentRuns()).isEqualTo(2);
        assertThat(properties.getSnapshotDir()).isEmpty();
        assertThat(properties.getDockerCommand()).isEqualTo("docker");
        assertThat(properties.getCleanupInterval()).isEqualTo(Duration.ofMinutes(1));
    }

    @Test
    void bindsOverridesFromHhAppPrefixAndKeepsOtherDefaults() {
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("hh.app.memory-mb", "4096");
        source.put("hh.app.cpu-count", "1.5");
        source.put("hh.app.preview-port-min", "21000");
        source.put("hh.app.preview-port-max", "21099");
        source.put("hh.app.preview-host", "preview.example.com");
        source.put("hh.app.container-idle-ttl", "PT10M");
        source.put("hh.app.container-start-timeout", "PT45S");
        source.put("hh.app.npm-install-timeout", "PT240S");
        source.put("hh.app.egress-mode", "allowlist");
        source.put("hh.app.snapshot-dir", "D:/data/app-snapshots");
        source.put("hh.app.npm-registry", "https://registry.npmmirror.com");
        source.put("hh.app.docker-command", "C:/Tools/docker.exe");
        source.put("hh.app.cleanup-interval", "PT2M");
        source.put("hh.app.max-concurrent-runs", "4");

        AppProperties properties = new Binder(new MapConfigurationPropertySource(source))
                .bind("hh.app", AppProperties.class)
                .get();

        assertThat(properties.getMemoryMb()).isEqualTo(4096);
        assertThat(properties.getCpuCount()).isEqualTo(1.5d);
        assertThat(properties.getPreviewPortMin()).isEqualTo(21000);
        assertThat(properties.getPreviewPortMax()).isEqualTo(21099);
        assertThat(properties.getPreviewHost()).isEqualTo("preview.example.com");
        assertThat(properties.getContainerIdleTtl()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.getContainerStartTimeout()).isEqualTo(Duration.ofSeconds(45));
        assertThat(properties.getNpmInstallTimeout()).isEqualTo(Duration.ofMinutes(4));
        assertThat(properties.getEgressMode()).isEqualTo("allowlist");
        assertThat(properties.getSnapshotDir()).isEqualTo("D:/data/app-snapshots");
        assertThat(properties.getNpmRegistry()).isEqualTo("https://registry.npmmirror.com");
        assertThat(properties.getDockerCommand()).isEqualTo("C:/Tools/docker.exe");
        assertThat(properties.getCleanupInterval()).isEqualTo(Duration.ofMinutes(2));
        assertThat(properties.getMaxConcurrentRuns()).isEqualTo(4);
        // 未覆盖的字段保持默认值
        assertThat(properties.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(properties.getRuntimeImage()).isEqualTo("hh-coder-app-runtime:local");
        assertThat(properties.getRunTimeout()).isEqualTo(Duration.ofMinutes(15));
        assertThat(properties.getBuildTimeout()).isEqualTo(Duration.ofSeconds(180));
        assertThat(properties.getPidsLimit()).isEqualTo(256);
        assertThat(properties.getVersionKeepCount()).isEqualTo(50);
    }

    @Test
    void publicEgressReflectsEgressMode() {
        AppProperties properties = new AppProperties();
        assertThat(properties.publicEgress()).isTrue();

        properties.setEgressMode("PUBLIC");
        assertThat(properties.publicEgress()).isTrue();

        properties.setEgressMode("allowlist");
        assertThat(properties.publicEgress()).isFalse();

        properties.setEgressMode(null);
        assertThat(properties.publicEgress()).isFalse();
    }

    @Test
    void previewUrlUsesLoopbackByDefaultAndConfiguredHostOtherwise() {
        AppProperties properties = new AppProperties();
        assertThat(properties.previewUrl(20001)).isEqualTo("http://127.0.0.1:20001");

        properties.setPreviewHost("  preview.local  ");
        assertThat(properties.previewUrl(20001)).isEqualTo("http://preview.local:20001");

        properties.setPreviewHost("");
        assertThat(properties.previewUrl(20999)).isEqualTo("http://127.0.0.1:20999");
    }

    @Test
    void snapshotRootDefaultsToWorkspaceAppVersionsAndHonorsOverride() {
        AppProperties properties = new AppProperties();
        Path workspace = Path.of("D:/orca/hh_coder/workspace");
        Path expected = workspace.toAbsolutePath().normalize().resolve("_app_versions");

        assertThat(properties.snapshotRoot(workspace)).isEqualTo(expected);
        assertThatThrownBy(() -> properties.snapshotRoot(null))
                .isInstanceOf(IllegalStateException.class);

        properties.setSnapshotDir("D:/data/app-snapshots");
        assertThat(properties.snapshotRoot(workspace))
                .isEqualTo(Path.of("D:/data/app-snapshots").toAbsolutePath().normalize());
    }
}
