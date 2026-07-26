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
import io.agentscope.harness.agent.filesystem.model.WriteResult;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxState;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SafeSandboxBackedFilesystemTest {

    @Test
    void executeDecodesCommandFromBase64Script() {
        SafeSandboxBackedFilesystem filesystem = new SafeSandboxBackedFilesystem();
        RecordingSandbox sandbox = new RecordingSandbox();
        filesystem.setSandbox(sandbox);

        var result = filesystem.execute(
                RuntimeContext.builder().userId("user-1").sessionId("room-1").build(),
                "python3 -c \"import os; print(os.listdir(\\\".\\\"))\"",
                5);

        assertThat(result.isSuccess()).isTrue();
        assertThat(sandbox.commands).singleElement().satisfies(command -> {
            assertThat(command).contains("base64 -d");
            assertThat(command).doesNotContain("python3 -c");
            assertThat(command).doesNotContain("os.listdir");
        });
    }

    @Test
    void writeUsesBase64CommandsInsteadOfShellQuotedContent() {
        SafeSandboxBackedFilesystem filesystem = new SafeSandboxBackedFilesystem();
        RecordingSandbox sandbox = new RecordingSandbox();
        filesystem.setSandbox(sandbox);

        WriteResult result = filesystem.write(
                RuntimeContext.builder().userId("user-1").sessionId("room-1").build(),
                "output/test.txt",
                "hello \"quoted\" world");

        assertThat(result.isSuccess()).isTrue();
        assertThat(sandbox.commands).anySatisfy(command -> assertThat(command).contains("base64 -d"));
        assertThat(sandbox.commands).noneSatisfy(command -> assertThat(command).contains("hello \"quoted\" world"));
    }

    private static final class RecordingSandbox implements Sandbox {

        private final List<String> commands = new ArrayList<>();

        @Override
        public void start() {}

        @Override
        public void stop() {}

        @Override
        public void close() {}

        @Override
        public boolean isRunning() {
            return true;
        }

        @Override
        public SandboxState getState() {
            return null;
        }

        @Override
        public ExecResult exec(RuntimeContext runtimeContext, String command, Integer timeoutSeconds) {
            commands.add(command);
            return new ExecResult(0, "", "", false);
        }

        @Override
        public InputStream persistWorkspace() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public void hydrateWorkspace(InputStream archive) {}
    }
}
