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

import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.JsonFileAgentStateStore;
import io.agentscope.extensions.redis.state.RedisAgentStateStore;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.SandboxFilesystemSpec;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.sandbox.layout.BindMountEntry;
import lombok.extern.slf4j.Slf4j;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Path;

@Slf4j
@Configuration
public class SandboxConfiguration {

    private final SandboxProperties props;

    @Value("${agentscope.redis.connection-minimum-idle-size:1}")
    private int redisConnectionMinimumIdleSize;

    @Value("${agentscope.redis.connection-pool-size:8}")
    private int redisConnectionPoolSize;

    @Value("${agentscope.redis.subscription-connection-minimum-idle-size:1}")
    private int redisSubscriptionConnectionMinimumIdleSize;

    @Value("${agentscope.redis.subscription-connection-pool-size:4}")
    private int redisSubscriptionConnectionPoolSize;

    @Value("${agentscope.redis.connect-timeout:3000}")
    private int redisConnectTimeout;

    @Value("${agentscope.redis.timeout:3000}")
    private int redisTimeout;

    @Value("${agentscope.redis.retry-attempts:2}")
    private int redisRetryAttempts;

    @Value("${agentscope.redis.retry-interval:1000}")
    private int redisRetryInterval;

    @Value("${agentscope.redis.dns-monitoring-interval:-1}")
    private long redisDnsMonitoringInterval;

    public SandboxConfiguration(SandboxProperties props) {
        this.props = props;
    }

    @Bean
    public SandboxFilesystemSpec dockerFilesystemSpec() {
        return dockerFilesystemSpec(null);
    }

    public SandboxFilesystemSpec dockerFilesystemSpec(Path outputDirectory) {
        DockerFilesystemSpec spec = new DockerFilesystemSpec()
                .image(props.getImage())
                .workspaceRoot(props.getWorkspaceRoot())
                .memorySizeBytes(props.getMemoryMb() * 1024L * 1024L)
                .cpuCount((long) props.getCpuCount())
                .network(props.getNetwork());
        spec.isolationScope(parseIsolationScope());

        if (outputDirectory != null) {
            spec.workspaceSpec(outputWorkspaceSpec(outputDirectory));
        }

        log.info("Docker sandbox configured: image={}, network={}, isolation={}",
                props.getImage(), props.getNetwork(), props.getIsolationScope());

        return spec;
    }

    private WorkspaceSpec outputWorkspaceSpec(Path outputDirectory) {
        WorkspaceSpec workspaceSpec = new WorkspaceSpec();
        workspaceSpec.setRoot(props.getWorkspaceRoot());

        BindMountEntry outputMount = new BindMountEntry();
        outputMount.setHostPath(outputDirectory.toAbsolutePath().normalize().toString());
        outputMount.setReadOnly(false);
        workspaceSpec.getEntries().put("output", outputMount);

        Path skillCacheDirectory = outputDirectory.getParent().resolve(".skills-cache");
        BindMountEntry skillCacheMount = new BindMountEntry();
        skillCacheMount.setHostPath(skillCacheDirectory.toAbsolutePath().normalize().toString());
        skillCacheMount.setReadOnly(false);
        workspaceSpec.getEntries().put(".skills-cache", skillCacheMount);
        return workspaceSpec;
    }

    private IsolationScope parseIsolationScope() {
        return switch (props.getIsolationScope().toUpperCase()) {
            case "SESSION" -> IsolationScope.SESSION;
            case "AGENT" -> IsolationScope.AGENT;
            case "GLOBAL" -> IsolationScope.GLOBAL;
            default -> IsolationScope.USER;
        };
    }

    @Bean
    @ConditionalOnProperty(value = "agentscope.redis.enabled", havingValue = "false",
            matchIfMissing = true)
    public AgentStateStore localAgentStateStore() {
        log.info("Using local JsonFileAgentStateStore");
        return new JsonFileAgentStateStore();
    }

    @Bean
    @ConditionalOnProperty(value = "agentscope.redis.enabled", havingValue = "true")
    public AgentStateStore redisAgentStateStore(RedisProperties redisProps) {
        log.info("Using RedisAgentStateStore: {}:{}", redisProps.getHost(), redisProps.getPort());
        Config config = new Config();

        String host = redisProps.getHost();
        int port = redisProps.getPort();
        String password = redisProps.getPassword();
        int database = redisProps.getDatabase();

        config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(database).setDnsMonitoringInterval(-1);

        if (password != null && !password.isEmpty()) {
            config.setPassword(password);
        }
        RedissonClient redisson = Redisson.create(config);
        return RedisAgentStateStore.builder()
                .redissonClient(redisson)
                .keyPrefix("hhapp:session:")
                .build();
    }

}
