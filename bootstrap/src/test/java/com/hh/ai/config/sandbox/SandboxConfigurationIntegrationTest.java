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

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClient;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class SandboxConfigurationIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void dockerFilesystemWritesArtifactsIntoHostOutputDirectory() throws Exception {
        Path workspace = tempDir.resolve("workspace");
        Path output = workspace.resolve("output");
        Files.createDirectories(output);

        SandboxProperties properties = new SandboxProperties();
        properties.setImage("python:3.12-slim");
        properties.setWorkspaceRoot("/workspace");
        DockerFilesystemSpec spec = (DockerFilesystemSpec) new SandboxConfiguration(properties)
                .dockerFilesystemSpec(output);
        SandboxContext sandboxContext = spec.toSandboxContext(workspace);
        DockerSandboxClient client = (DockerSandboxClient) sandboxContext.getClient();
        DockerSandboxClientOptions options = (DockerSandboxClientOptions) sandboxContext.getClientOptions();
        Sandbox sandbox = client.create(sandboxContext.getWorkspaceSpec(), sandboxContext.getSnapshotSpec(), options);
        SandboxBackedFilesystem filesystem = new SafeSandboxBackedFilesystem();
        filesystem.setSandbox(sandbox);
        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId("user-1")
                .sessionId("room-1")
                .build();

        try {
            sandbox.start();

            var executeResponse = filesystem.execute(runtimeContext,
                    "pwd && ls -la output && python - <<'PY'\nfrom pathlib import Path\nPath('output/execute-write.txt').write_text('from execute\\n')\nPY",
                    30);
            var writeResult = filesystem.write(runtimeContext, "output/sandbox-write.txt",
                    "from write_file\n");
            var editResult = filesystem.edit(runtimeContext, "output/sandbox-write.txt",
                    "from write_file\n", "from edit_file\n", false);

            assertThat(executeResponse.exitCode()).isZero();
            assertThat(writeResult.isSuccess())
                    .as(writeResult.error())
                    .isTrue();
            assertThat(editResult.isSuccess())
                    .as(editResult.error())
                    .isTrue();
            assertThat(Files.readString(output.resolve("execute-write.txt"))).isEqualTo("from execute\n");
            assertThat(Files.readString(output.resolve("sandbox-write.txt"))).isEqualTo("from edit_file\n");
        } finally {
            sandbox.close();
        }
    }
}
