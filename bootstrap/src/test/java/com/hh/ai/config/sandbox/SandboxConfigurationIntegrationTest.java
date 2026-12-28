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
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxExecutionGuard;
import io.agentscope.harness.agent.sandbox.SandboxManager;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClient;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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

    @Test
    void roomScopedStatesCreateIsolatedConcurrentSandboxesForTheSameUser() throws Exception {
        Path appA = tempDir.resolve("concurrent").resolve("app-a");
        Path appB = tempDir.resolve("concurrent").resolve("app-b");
        Path outputA = appA.resolve("output");
        Path outputB = appB.resolve("output");
        Files.createDirectories(outputA);
        Files.createDirectories(outputB);

        SandboxProperties properties = new SandboxProperties();
        properties.setImage("python:3.12-slim");
        properties.setWorkspaceRoot("/workspace");
        SandboxConfiguration configuration = new SandboxConfiguration(properties);
        AgentStateStore sharedStore = new InMemoryStateStore();
        RuntimeContext runtimeContext = RuntimeContext.builder()
                .userId("user-1")
                .sessionId("conversation-1")
                .build();

        SandboxContext contextA = configuration.dockerFilesystemSpec(outputA).toSandboxContext(appA);
        SandboxContext contextB = configuration.dockerFilesystemSpec(outputB).toSandboxContext(appB);
        SandboxManager managerA = new SandboxManager(contextA.getClient(),
                new SessionSandboxStateStore(new RoomScopedAgentStateStore(sharedStore, "app-a"), "agent-1"),
                "agent-1", SandboxExecutionGuard.noop());
        SandboxManager managerB = new SandboxManager(contextB.getClient(),
                new SessionSandboxStateStore(new RoomScopedAgentStateStore(sharedStore, "app-b"), "agent-1"),
                "agent-1", SandboxExecutionGuard.noop());

        SandboxAcquireResult resultA = managerA.acquire(contextA, runtimeContext);
        SandboxAcquireResult resultB = managerB.acquire(contextB, runtimeContext);
        Sandbox sandboxA = resultA.getSandbox();
        Sandbox sandboxB = resultB.getSandbox();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            assertThat(sandboxA.getState().getSessionId())
                    .isNotBlank()
                    .isNotEqualTo(sandboxB.getState().getSessionId());

            Future<?> startA = pool.submit(() -> {
                sandboxA.start();
                var response = sandboxA.exec(runtimeContext, "echo A > output/from-a.txt", 30);
                assertThat(response.exitCode()).isZero();
                return null;
            });
            Future<?> startB = pool.submit(() -> {
                sandboxB.start();
                var response = sandboxB.exec(runtimeContext, "echo B > output/from-b.txt", 30);
                assertThat(response.exitCode()).isZero();
                return null;
            });
            startA.get(120, TimeUnit.SECONDS);
            startB.get(120, TimeUnit.SECONDS);

            assertThat(Files.readString(outputA.resolve("from-a.txt"))).contains("A");
            assertThat(Files.readString(outputB.resolve("from-b.txt"))).contains("B");
            assertThat(outputA.resolve("from-b.txt")).doesNotExist();
            assertThat(outputB.resolve("from-a.txt")).doesNotExist();
        } finally {
            pool.shutdownNow();
            sandboxA.close();
            sandboxB.close();
        }
    }

    private static final class InMemoryStateStore implements AgentStateStore {

        private final Map<String, State> states = new HashMap<>();
        private final Map<String, List<? extends State>> lists = new HashMap<>();
        private final Set<String> sessions = new LinkedHashSet<>();

        private static String user(String userId) {
            return userId == null || userId.isBlank() ? "__anon__" : userId;
        }

        private static String key(String userId, String sessionId, String stateKey) {
            return user(userId) + "|" + sessionId + "|" + stateKey;
        }

        private static String sessionKey(String userId, String sessionId) {
            return user(userId) + "|" + sessionId;
        }

        @Override
        public void save(String userId, String sessionId, String stateKey, State state) {
            sessions.add(sessionKey(userId, sessionId));
            states.put(key(userId, sessionId, stateKey), state);
        }

        @Override
        public void save(String userId, String sessionId, String stateKey, List<? extends State> states) {
            sessions.add(sessionKey(userId, sessionId));
            lists.put(key(userId, sessionId, stateKey), new ArrayList<>(states));
        }

        @Override
        public <T extends State> Optional<T> get(String userId, String sessionId, String stateKey, Class<T> type) {
            State state = states.get(key(userId, sessionId, stateKey));
            return type.isInstance(state) ? Optional.of(type.cast(state)) : Optional.empty();
        }

        @Override
        public <T extends State> List<T> getList(String userId, String sessionId, String stateKey, Class<T> type) {
            List<? extends State> list = lists.get(key(userId, sessionId, stateKey));
            if (list == null) {
                return List.of();
            }
            return list.stream().filter(type::isInstance).map(type::cast).toList();
        }

        @Override
        public boolean exists(String userId, String sessionId) {
            return sessions.contains(sessionKey(userId, sessionId));
        }

        @Override
        public void delete(String userId, String sessionId) {
            sessions.remove(sessionKey(userId, sessionId));
            String prefix = sessionKey(userId, sessionId) + "|";
            states.keySet().removeIf(key -> key.startsWith(prefix));
            lists.keySet().removeIf(key -> key.startsWith(prefix));
        }

        @Override
        public void delete(String userId, String sessionId, String stateKey) {
            states.remove(key(userId, sessionId, stateKey));
            lists.remove(key(userId, sessionId, stateKey));
        }

        @Override
        public Set<String> listSessionIds(String userId) {
            String prefix = user(userId) + "|";
            Set<String> ids = new LinkedHashSet<>();
            for (String sessionKey : sessions) {
                if (sessionKey.startsWith(prefix)) {
                    ids.add(sessionKey.substring(prefix.length()));
                }
            }
            return ids;
        }
    }
}
