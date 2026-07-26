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

import io.agentscope.harness.agent.sandbox.layout.BindMountEntry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SandboxConfigurationTest {

    @TempDir
    Path tempDir;

    @Test
    void dockerFilesystemSpecBindMountsRoomOutputToSandboxOutput() {
        SandboxConfiguration configuration = new SandboxConfiguration(new SandboxProperties());
        Path outputDirectory = tempDir.resolve("workspace").resolve("user-1").resolve("room-1").resolve("output");

        var context = configuration.dockerFilesystemSpec(outputDirectory)
                .toSandboxContext(tempDir.resolve("workspace"));

        var outputEntry = context.getWorkspaceSpec().getEntries().get("output");
        assertThat(outputEntry).isInstanceOf(BindMountEntry.class);
        BindMountEntry bindMount = (BindMountEntry) outputEntry;
        assertThat(bindMount.getHostPath()).isEqualTo(outputDirectory.toAbsolutePath().normalize().toString());
        assertThat(bindMount.isReadOnly()).isFalse();

        var skillCacheEntry = context.getWorkspaceSpec().getEntries().get(".skills-cache");
        assertThat(skillCacheEntry).isInstanceOf(BindMountEntry.class);
        BindMountEntry skillCacheMount = (BindMountEntry) skillCacheEntry;
        assertThat(skillCacheMount.getHostPath())
                .isEqualTo(outputDirectory.getParent().resolve(".skills-cache").toAbsolutePath().normalize().toString());
        assertThat(skillCacheMount.isReadOnly()).isFalse();
    }
}
