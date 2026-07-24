# Agent Warmup TTL Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make chat-room agents warm up when a room opens, stay cached for smooth send/interrupt flows, and expire after an idle TTL.

**Architecture:** Keep `AgentEngine` as the owner of `HarnessAgent` lifecycle. Add explicit warmup, in-flight build de-duplication, last-access tracking, TTL eviction, and latest-wins interrupt reuse. Add a chat-room warmup API and a frontend fire-and-forget call when `roomId` changes.

**Tech Stack:** Spring Boot 3, Java 21, Reactor, AgentScope `HarnessAgent`, MyBatis-Plus, React 18, Vite, TypeScript, Axios.

## Global Constraints

- Default agent idle TTL: `PT30M`.
- Default cleanup interval: `PT5M`.
- Cache key remains `{roomId}:{agentId}`.
- Warmup must return without waiting for agent construction.
- `send` must remain able to build on demand when warmup fails or has not completed.
- `interrupt` must not evict/rebuild the agent during normal operation.
- Rapid consecutive interrupts must remain latest-wins.
- Clear/delete/remove/config-change paths must evict affected agents immediately.
- Use Java 21 test command with explicit local toolchain on this machine:
  `powershell -Command "$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am \"-Dtest=AgentEngineTest,ChatRoomServiceImplTest,ChatRoomControllerTest,AgentServiceImplTest\" \"-Dsurefire.failIfNoSpecifiedTests=false\" test"`

---

## File Structure

- Modify `bootstrap/src/main/java/com/hh/ai/config/AgentRuntimeProperties.java`: new `@ConfigurationProperties(prefix = "hh.agent")` record with `Duration idleTtl` and `Duration cleanupInterval`.
- Modify `bootstrap/src/main/java/com/hh/ai/HhApplication.java`: add `AgentRuntimeProperties.class` to `@EnableConfigurationProperties`.
- Modify `bootstrap/src/main/resources/application.yaml`: add `hh.agent.idle-ttl` and `hh.agent.cleanup-interval`.
- Modify `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`: implement warmup, in-flight build guard, last-access tracking, TTL cleanup, explicit eviction, and interrupt reuse.
- Modify `bootstrap/src/main/java/com/hh/ai/chat/service/ChatRoomService.java`: add `void warmup(String roomId)`.
- Modify `bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java`: implement warmup, evict removed room agents, warm newly added room agents.
- Modify `bootstrap/src/main/java/com/hh/ai/chat/controller/ChatRoomController.java`: add `POST /chat-rooms/{id}/warmup`.
- Modify `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java`: inject `AgentEngine` and evict all cached sessions for an agent after update/delete.
- Modify `front/src/api/chat-room.ts`: add `warmupChatRoom(roomId: string)`.
- Modify `front/src/pages/chat/index.tsx`: fire-and-forget warmup on room selection.
- Modify tests under `bootstrap/src/test/java/...`: add/update unit tests for each backend behavior.

---

### Task 1: Runtime Configuration

**Files:**
- Create: `bootstrap/src/main/java/com/hh/ai/config/AgentRuntimeProperties.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/HhApplication.java`
- Modify: `bootstrap/src/main/resources/application.yaml`
- Test: `bootstrap/src/test/java/com/hh/ai/config/PropertiesTest.java`

**Interfaces:**
- Produces: `new AgentRuntimeProperties(Duration idleTtl, Duration cleanupInterval)`.
- Produces: `AgentRuntimeProperties.normalizedIdleTtl()` and `normalizedCleanupInterval()` returning positive durations with defaults.

- [ ] **Step 1: Write the failing configuration test**

Add to `PropertiesTest`:

```java
@Test
void agentRuntimePropertiesUseConfiguredDurations() {
    AgentRuntimeProperties properties = new AgentRuntimeProperties(Duration.ofMinutes(10), Duration.ofMinutes(2));

    assertThat(properties.normalizedIdleTtl()).isEqualTo(Duration.ofMinutes(10));
    assertThat(properties.normalizedCleanupInterval()).isEqualTo(Duration.ofMinutes(2));
}

@Test
void agentRuntimePropertiesFallBackToDefaultsWhenNonPositive() {
    AgentRuntimeProperties properties = new AgentRuntimeProperties(Duration.ZERO, Duration.ofSeconds(-1));

    assertThat(properties.normalizedIdleTtl()).isEqualTo(Duration.ofMinutes(30));
    assertThat(properties.normalizedCleanupInterval()).isEqualTo(Duration.ofMinutes(5));
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=PropertiesTest#agentRuntimePropertiesUseConfiguredDurations+agentRuntimePropertiesFallBackToDefaultsWhenNonPositive" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: compile failure because `AgentRuntimeProperties` does not exist.

- [ ] **Step 3: Implement runtime properties**

Create `AgentRuntimeProperties.java`:

```java
package com.hh.ai.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "hh.agent")
public record AgentRuntimeProperties(Duration idleTtl, Duration cleanupInterval) {

    private static final Duration DEFAULT_IDLE_TTL = Duration.ofMinutes(30);
    private static final Duration DEFAULT_CLEANUP_INTERVAL = Duration.ofMinutes(5);

    public Duration normalizedIdleTtl() {
        return positiveOrDefault(idleTtl, DEFAULT_IDLE_TTL);
    }

    public Duration normalizedCleanupInterval() {
        return positiveOrDefault(cleanupInterval, DEFAULT_CLEANUP_INTERVAL);
    }

    private Duration positiveOrDefault(Duration value, Duration fallback) {
        return value == null || value.isZero() || value.isNegative() ? fallback : value;
    }
}
```

Update `HhApplication` imports and annotation:

```java
import com.hh.ai.config.AgentRuntimeProperties;
```

```java
@EnableConfigurationProperties({SkillCenterProperties.class, WorkspaceProperties.class, AgentRuntimeProperties.class})
```

Update `application.yaml`:

```yaml
hh:
  skill:
    base-dir: E:\demo\java\hh_coder\testskill
  workspace:
    base-dir: E:\demo\java\hh_coder\workspace
  agent:
    idle-ttl: ${HH_AGENT_IDLE_TTL:PT30M}
    cleanup-interval: ${HH_AGENT_CLEANUP_INTERVAL:PT5M}
```

- [ ] **Step 4: Run the test to verify it passes**

Run the same Maven command from Step 2.

- [ ] **Step 5: Commit**

```powershell
git add bootstrap/src/main/java/com/hh/ai/config/AgentRuntimeProperties.java bootstrap/src/main/java/com/hh/ai/HhApplication.java bootstrap/src/main/resources/application.yaml bootstrap/src/test/java/com/hh/ai/config/PropertiesTest.java
git commit -m "feat: add agent runtime ttl config"
```

---

### Task 2: AgentEngine Warmup And Build De-Duplication

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`
- Test: `bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java`

**Interfaces:**
- Consumes: `AgentRuntimeProperties`.
- Produces: `void warmup(String roomId, List<AgentDO> agents)`.
- Produces: `void warmup(String roomId, AgentDO agent)`.
- Produces: cached-agent acquisition through a private `agentFor(String roomId, AgentDO agent)`.

- [ ] **Step 1: Write failing warmup tests**

Add tests:

```java
@Test
void warmupBuildsAgentBeforeFirstMessageAndSendReusesIt() {
    AgentBuilder agentBuilder = mock(AgentBuilder.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    HarnessAgent harnessAgent = mock(HarnessAgent.class);
    AgentStateStore stateStore = mock(AgentStateStore.class);
    AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
    when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
    when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
            .thenReturn(Flux.just(new AgentEndEvent("reply-1")));
    AgentEngine engine = new AgentEngine(
            agentBuilder,
            new SseAdapter(),
            roomSseHub,
            messageMapper,
            new WorkspaceProperties(workspaceRoot.toString()),
            stateStore,
            new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

    engine.warmup("room-1", List.of(agent));
    verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
    engine.executeStream("room-1", agent, "hi");

    verify(agentBuilder, times(1)).build(agent, "room-1");
    verify(harnessAgent).streamEvents(any(Msg.class), any(RuntimeContext.class));
}

@Test
void concurrentWarmupAndSendBuildOnlyOneAgent() throws Exception {
    AgentBuilder agentBuilder = mock(AgentBuilder.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    HarnessAgent harnessAgent = mock(HarnessAgent.class);
    AgentStateStore stateStore = mock(AgentStateStore.class);
    AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
    CountDownLatch buildStarted = new CountDownLatch(1);
    CountDownLatch releaseBuild = new CountDownLatch(1);
    when(agentBuilder.build(agent, "room-1")).thenAnswer(invocation -> {
        buildStarted.countDown();
        assertThat(releaseBuild.await(1, TimeUnit.SECONDS)).isTrue();
        return harnessAgent;
    });
    when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
            .thenReturn(Flux.just(new AgentEndEvent("reply-1")));
    AgentEngine engine = new AgentEngine(
            agentBuilder,
            new SseAdapter(),
            roomSseHub,
            messageMapper,
            new WorkspaceProperties(workspaceRoot.toString()),
            stateStore,
            new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

    engine.warmup("room-1", agent);
    assertThat(buildStarted.await(1, TimeUnit.SECONDS)).isTrue();
    CompletableFuture<Void> send = CompletableFuture.runAsync(() -> engine.executeStream("room-1", agent, "hi"));
    releaseBuild.countDown();
    send.get(1, TimeUnit.SECONDS);

    verify(agentBuilder, times(1)).build(agent, "room-1");
}
```

Add imports: `com.hh.ai.config.AgentRuntimeProperties`, `java.time.Duration`, and `java.util.concurrent.CompletableFuture`.

- [ ] **Step 2: Run tests to verify they fail**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest#warmupBuildsAgentBeforeFirstMessageAndSendReusesIt+concurrentWarmupAndSendBuildOnlyOneAgent" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: compile failure because `warmup` and the new constructor signature are missing.

- [ ] **Step 3: Implement cached acquisition**

In `AgentEngine`, add fields:

```java
private final AgentRuntimeProperties agentRuntimeProperties;
private final Map<String, CompletableFuture<HarnessAgent>> agentBuilds = new ConcurrentHashMap<>();
private final Map<String, AtomicLong> lastAccessTimes = new ConcurrentHashMap<>();
```

Replace direct `agents.computeIfAbsent(...)` in `executeStream` with:

```java
HarnessAgent harnessAgent = agentFor(roomId, agent);
```

Add:

```java
public void warmup(String roomId, List<AgentDO> roomAgents) {
    if (roomAgents == null || roomAgents.isEmpty()) {
        return;
    }
    roomAgents.forEach(agent -> warmup(roomId, agent));
}

public void warmup(String roomId, AgentDO agent) {
    String cacheKey = cacheKey(roomId, agent.getId());
    agentBuildFuture(cacheKey, roomId, agent);
}

private HarnessAgent agentFor(String roomId, AgentDO agent) {
    String cacheKey = cacheKey(roomId, agent.getId());
    try {
        HarnessAgent harnessAgent = agentBuildFuture(cacheKey, roomId, agent).join();
        touch(cacheKey);
        return harnessAgent;
    } catch (RuntimeException ex) {
        agentBuilds.remove(cacheKey);
        agents.remove(cacheKey);
        throw ex;
    }
}

private CompletableFuture<HarnessAgent> agentBuildFuture(String cacheKey, String roomId, AgentDO agent) {
    HarnessAgent existing = agents.get(cacheKey);
    if (existing != null) {
        touch(cacheKey);
        return CompletableFuture.completedFuture(existing);
    }
    return agentBuilds.computeIfAbsent(cacheKey, ignored -> CompletableFuture.supplyAsync(() -> {
        HarnessAgent built = agentBuilder.build(agent, roomId);
        agents.put(cacheKey, built);
        touch(cacheKey);
        return built;
    }).whenComplete((built, ex) -> {
        agentBuilds.remove(cacheKey);
        if (ex != null) {
            log.warn("Failed to warm up agent. roomId={}, agentId={}", roomId, agent.getId(), ex);
            roomSseHub.emit(roomId, new GraphNodeResponse(
                    "error",
                    agent.getId(),
                    agent.getName(),
                    Map.of("message", "Failed to warm up agent")));
        }
    }));
}

private void touch(String cacheKey) {
    lastAccessTimes.computeIfAbsent(cacheKey, ignored -> new AtomicLong()).set(System.currentTimeMillis());
}
```

- [ ] **Step 4: Update existing tests constructor calls**

Every `new AgentEngine(...)` in `AgentEngineTest` must pass:

```java
new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5))
```

- [ ] **Step 5: Run tests to verify pass**

Run the command from Step 2.

- [ ] **Step 6: Commit**

```powershell
git add bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java
git commit -m "feat: warm up cached chat agents"
```

---

### Task 3: Chat Warmup API

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/chat/service/ChatRoomService.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/chat/controller/ChatRoomController.java`
- Test: `bootstrap/src/test/java/com/hh/ai/chat/service/impl/ChatRoomServiceImplTest.java`
- Test: `bootstrap/src/test/java/com/hh/ai/chat/controller/ChatRoomControllerTest.java`

**Interfaces:**
- Produces: `ChatRoomService.warmup(String roomId)`.
- Produces: `POST /chat-rooms/{id}/warmup`.

- [ ] **Step 1: Write failing service/controller tests**

Add to `ChatRoomServiceImplTest`:

```java
@Test
void warmupDelegatesInvitedAgentsToAgentEngine() {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    AgentService agentService = mock(AgentService.class);
    AgentEngine agentEngine = mock(AgentEngine.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    when(roomMapper.selectOne(any())).thenReturn(ChatRoomDO.builder()
            .id("room-1")
            .ownerId("user-1")
            .title("Website")
            .agentIds("[\"agent-1\"]")
            .deleted(0)
            .build());
    AgentDO agent = AgentDO.builder().id("agent-1").name("Builder").userId("user-1").build();
    when(agentService.listOwnedByIds(List.of("agent-1"))).thenReturn(List.of(agent));
    ChatRoomServiceImpl service = new ChatRoomServiceImpl(
            roomMapper,
            messageMapper,
            agentService,
            agentEngine,
            roomSseHub,
            new WorkspaceProperties(workspaceRoot.toString()));

    service.warmup("room-1");

    verify(agentEngine).warmup("room-1", List.of(agent));
}
```

Add to `ChatRoomControllerTest`:

```java
@Test
void warmupDelegatesToChatRoomService() {
    ChatRoomService chatRoomService = mock(ChatRoomService.class);
    ChatRoomController controller = new ChatRoomController(chatRoomService);

    controller.warmup("room-1");

    verify(chatRoomService).warmup("room-1");
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=ChatRoomServiceImplTest#warmupDelegatesInvitedAgentsToAgentEngine,ChatRoomControllerTest#warmupDelegatesToChatRoomService" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: compile failure because `warmup` methods do not exist.

- [ ] **Step 3: Implement API**

Add to `ChatRoomService`:

```java
void warmup(String roomId);
```

Add to `ChatRoomServiceImpl`:

```java
@Override
public void warmup(String roomId) {
    ChatRoomDO room = loadOwnedRoom(roomId);
    List<AgentDO> roomAgents = agentService.listOwnedByIds(readAgentIds(room.getAgentIds()));
    agentEngine.warmup(room.getId(), roomAgents);
}
```

Add to `ChatRoomController`:

```java
@PostMapping("/chat-rooms/{id}/warmup")
public Result<Void> warmup(@PathVariable String id) {
    chatRoomService.warmup(id);
    return Results.success();
}
```

- [ ] **Step 4: Run tests to verify pass**

Run the command from Step 2.

- [ ] **Step 5: Commit**

```powershell
git add bootstrap/src/main/java/com/hh/ai/chat/service/ChatRoomService.java bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java bootstrap/src/main/java/com/hh/ai/chat/controller/ChatRoomController.java bootstrap/src/test/java/com/hh/ai/chat/service/impl/ChatRoomServiceImplTest.java bootstrap/src/test/java/com/hh/ai/chat/controller/ChatRoomControllerTest.java
git commit -m "feat: add chat room agent warmup api"
```

---

### Task 4: Interrupt Reuses Cached Agent

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`
- Test: `bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java`

**Interfaces:**
- Consumes: `agentFor(String roomId, AgentDO agent)`.
- Preserves: `interruptAndReplan(String roomId, AgentDO agent, String message, String userId)`.

- [ ] **Step 1: Write failing interrupt reuse test**

Add:

```java
@Test
void interruptAndReplanReusesCachedAgentInsteadOfRebuilding() {
    AgentBuilder agentBuilder = mock(AgentBuilder.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    HarnessAgent harnessAgent = mock(HarnessAgent.class);
    AgentStateStore stateStore = mock(AgentStateStore.class);
    AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
    Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
    when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
    when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
            .thenReturn(activeStream.asFlux())
            .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
    AgentEngine engine = new AgentEngine(
            agentBuilder,
            new SseAdapter(),
            roomSseHub,
            messageMapper,
            new WorkspaceProperties(workspaceRoot.toString()),
            stateStore,
            new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

    engine.executeStream("room-1", agent, "Japan trip plan");
    engine.interruptAndReplan("room-1", agent, "I meant Argentina trip plan");

    verify(agentBuilder, timeout(1000).times(1)).build(agent, "room-1");
    verify(harnessAgent, timeout(1000)).interrupt(any(UserMessage.class));
    verify(harnessAgent, timeout(1000).times(2)).streamEvents(any(Msg.class), any(RuntimeContext.class));
}
```

- [ ] **Step 2: Run test to verify it fails**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest#interruptAndReplanReusesCachedAgentInsteadOfRebuilding" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: failure because current interrupt removes the agent and rebuilds.

- [ ] **Step 3: Implement interrupt reuse**

In `interruptAndReplan`, remove:

```java
HarnessAgent staleAgent = agents.remove(cacheKey);
if (staleAgent != null) {
    closeAgentAsync(staleAgent, roomId, agent.getId());
}
```

Pass the cached agent into the async replan:

```java
HarnessAgent harnessAgent = agentFor(roomId, agent);
touch(cacheKey);
replanAfterInterruptAsync(cacheKey, replanVersion, roomId, agent, message, userId, activeStream, harnessAgent);
```

Update `replanAfterInterruptAsync` signature and body:

```java
private void replanAfterInterruptAsync(String cacheKey, long replanVersion, String roomId, AgentDO agent,
                                       String message, String userId, ActiveStream activeStream,
                                       HarnessAgent harnessAgent) {
    CompletableFuture.runAsync(() -> {
        if (!isLatestReplan(cacheKey, replanVersion)) {
            return;
        }
        if (activeStream != null) {
            persistReply(activeStream.roomId(), activeStream.agent(), activeStream.replyBuffer(),
                    activeStream.toolEvents(), activeStream.persisted());
        }
        if (!isLatestReplan(cacheKey, replanVersion)) {
            return;
        }
        harnessAgent.interrupt(new UserMessage(message == null ? "" : message));
        persistUserIntervention(roomId, userId, message);
        if (!isLatestReplan(cacheKey, replanVersion)) {
            return;
        }
        executeStream(roomId, agent, interventionInput(message));
    }).exceptionally(ex -> {
        log.warn("Failed to restart interrupted agent. roomId={}, agentId={}", roomId, agent.getId(), ex);
        roomSseHub.emit(roomId, new GraphNodeResponse(
                "error",
                agent.getId(),
                agent.getName(),
                Map.of("message", "Failed to restart interrupted agent")));
        return null;
    });
}
```

- [ ] **Step 4: Run interrupt tests**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest#interruptAndReplanReusesCachedAgentInsteadOfRebuilding+interruptAndReplanStopsActiveStreamAndStartsLatestInstructionImmediately+interruptAndReplanDoesNotWaitForRestartStreamToStart+rapidInterruptsOnlyStartLatestRestart" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

- [ ] **Step 5: Commit**

```powershell
git add bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java
git commit -m "feat: reuse warm agent on interrupt"
```

---

### Task 5: Explicit Eviction

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java`
- Test: `bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java`
- Test: `bootstrap/src/test/java/com/hh/ai/chat/service/impl/ChatRoomServiceImplTest.java`
- Test: `bootstrap/src/test/java/com/hh/ai/agent/service/impl/AgentServiceImplTest.java`

**Interfaces:**
- Produces: `void evictAgent(String roomId, String agentId)`.
- Produces: `void evictAgentEverywhere(String agentId)`.

- [ ] **Step 1: Write failing eviction tests**

Add to `AgentEngineTest`:

```java
@Test
void evictAgentClosesAndRebuildsOnNextUse() throws Exception {
    AgentBuilder agentBuilder = mock(AgentBuilder.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    HarnessAgent firstAgent = mock(HarnessAgent.class);
    HarnessAgent secondAgent = mock(HarnessAgent.class);
    AgentStateStore stateStore = mock(AgentStateStore.class);
    AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
    when(agentBuilder.build(agent, "room-1")).thenReturn(firstAgent, secondAgent);
    when(firstAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
            .thenReturn(Flux.just(new AgentEndEvent("reply-1")));
    when(secondAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
            .thenReturn(Flux.just(new AgentEndEvent("reply-2")));
    AgentEngine engine = new AgentEngine(
            agentBuilder,
            new SseAdapter(),
            roomSseHub,
            messageMapper,
            new WorkspaceProperties(workspaceRoot.toString()),
            stateStore,
            new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

    engine.executeStream("room-1", agent, "hi");
    engine.evictAgent("room-1", "agent-1");
    engine.executeStream("room-1", agent, "hi again");

    verify(firstAgent).close();
    verify(agentBuilder, times(2)).build(agent, "room-1");
}
```

Add service tests:

```java
@Test
void updateAgentsEvictsRemovedAgentsAndWarmsAddedAgents() {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    ChatRoomMapper roomMapper = mock(ChatRoomMapper.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    AgentService agentService = mock(AgentService.class);
    AgentEngine agentEngine = mock(AgentEngine.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatRoomDO room = ChatRoomDO.builder()
            .id("room-1")
            .ownerId("user-1")
            .title("Website")
            .agentIds("[\"agent-1\"]")
            .deleted(0)
            .build();
    when(roomMapper.selectOne(any())).thenReturn(room);
    AgentDO added = AgentDO.builder().id("agent-2").name("Builder").userId("user-1").build();
    when(agentService.listOwnedByIds(List.of("agent-2"))).thenReturn(List.of(added));
    ChatRoomServiceImpl service = new ChatRoomServiceImpl(
            roomMapper,
            messageMapper,
            agentService,
            agentEngine,
            roomSseHub,
            new WorkspaceProperties(workspaceRoot.toString()));
    ChatRoomAgentsRequest request = new ChatRoomAgentsRequest();
    request.setAgentIds(List.of("agent-2"));

    service.updateAgents("room-1", request);

    verify(agentEngine).evictAgent("room-1", "agent-1");
    verify(agentEngine).warmup("room-1", List.of(added));
}
```

Add to `AgentServiceImplTest`:

```java
@Test
void updateEvictsCachedAgentSessions() {
    UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
    AgentMapper agentMapper = mock(AgentMapper.class);
    ModelConfigMapper modelConfigMapper = mock(ModelConfigMapper.class);
    AgentEngine agentEngine = mock(AgentEngine.class);
    when(agentMapper.selectOne(any())).thenReturn(AgentDO.builder()
            .id("agent-1")
            .userId("user-1")
            .name("Planner")
            .modelConfigId("model-1")
            .deleted(0)
            .build());
    AgentUpdateRequest request = new AgentUpdateRequest();
    request.setSysPrompt("new prompt");
    AgentServiceImpl service = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine);

    service.update("agent-1", request);

    verify(agentEngine).evictAgentEverywhere("agent-1");
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest#evictAgentClosesAndRebuildsOnNextUse,ChatRoomServiceImplTest#updateAgentsEvictsRemovedAgentsAndWarmsAddedAgents,AgentServiceImplTest#updateEvictsCachedAgentSessions" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

- [ ] **Step 3: Implement engine eviction**

Add:

```java
public void evictAgent(String roomId, String agentId) {
    String cacheKey = cacheKey(roomId, agentId);
    replanVersions.remove(cacheKey);
    lastAccessTimes.remove(cacheKey);
    agentBuilds.remove(cacheKey);
    ActiveStream activeStream = activeStreams.remove(cacheKey);
    if (activeStream != null && !activeStream.subscription().isDisposed()) {
        activeStream.subscription().dispose();
    }
    HarnessAgent removed = agents.remove(cacheKey);
    if (removed != null) {
        closeAgent(removed, roomId, agentId);
    }
}

public void evictAgentEverywhere(String agentId) {
    List<String> keys = agents.keySet().stream()
            .filter(key -> key.endsWith(":" + agentId))
            .toList();
    keys.forEach(key -> evictAgent(key.substring(0, key.length() - agentId.length() - 1), agentId));
}

private void closeAgent(HarnessAgent harnessAgent, String roomId, String agentId) {
    try {
        harnessAgent.close();
    } catch (Exception ex) {
        log.warn("Failed to close cached agent. roomId={}, agentId={}", roomId, agentId, ex);
    }
}
```

Use `evictAgent(...)` inside `clearSessions` instead of duplicating map removals.

- [ ] **Step 4: Implement service eviction**

In `ChatRoomServiceImpl.updateAgents`, compute old and new IDs:

```java
List<String> previousAgentIds = readAgentIds(room.getAgentIds());
List<String> agentIds = request == null || request.getAgentIds() == null ? List.of() : request.getAgentIds();
List<AgentDO> nextAgents = agentService.listOwnedByIds(agentIds);
previousAgentIds.stream()
        .filter(previousId -> !agentIds.contains(previousId))
        .forEach(previousId -> agentEngine.evictAgent(room.getId(), previousId));
room.setAgentIds(writeAgentIds(agentIds));
chatRoomMapper.updateById(room);
List<AgentDO> addedAgents = nextAgents.stream()
        .filter(agent -> !previousAgentIds.contains(agent.getId()))
        .toList();
agentEngine.warmup(room.getId(), addedAgents);
```

In `AgentServiceImpl`, add `AgentEngine agentEngine` constructor dependency and call `agentEngine.evictAgentEverywhere(record.getId())` after successful `updateById` and `deleteById`. Update existing tests to instantiate `AgentServiceImpl(agentMapper, modelConfigMapper, mock(AgentEngine.class))`.

- [ ] **Step 5: Run tests to verify pass**

Run the command from Step 2.

- [ ] **Step 6: Commit**

```powershell
git add bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java bootstrap/src/main/java/com/hh/ai/agent/service/impl/AgentServiceImpl.java bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java bootstrap/src/test/java/com/hh/ai/chat/service/impl/ChatRoomServiceImplTest.java bootstrap/src/test/java/com/hh/ai/agent/service/impl/AgentServiceImplTest.java
git commit -m "feat: evict cached agents on lifecycle changes"
```

---

### Task 6: TTL Cleanup

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`
- Test: `bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java`

**Interfaces:**
- Produces: package-visible or public `void cleanupIdleAgents()` for scheduled and test invocation.

- [ ] **Step 1: Write failing TTL test**

Add:

```java
@Test
void cleanupIdleAgentsEvictsExpiredCachedAgents() throws Exception {
    AgentBuilder agentBuilder = mock(AgentBuilder.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    HarnessAgent harnessAgent = mock(HarnessAgent.class);
    AgentStateStore stateStore = mock(AgentStateStore.class);
    AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
    when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
    when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class)))
            .thenReturn(Flux.just(new AgentEndEvent("reply-1")));
    AgentEngine engine = new AgentEngine(
            agentBuilder,
            new SseAdapter(),
            roomSseHub,
            messageMapper,
            new WorkspaceProperties(workspaceRoot.toString()),
            stateStore,
            new AgentRuntimeProperties(Duration.ofMillis(1), Duration.ofMinutes(5)));

    engine.executeStream("room-1", agent, "hi");
    Thread.sleep(20);
    engine.cleanupIdleAgents();
    engine.executeStream("room-1", agent, "hi again");

    verify(harnessAgent).close();
    verify(agentBuilder, times(2)).build(agent, "room-1");
}
```

- [ ] **Step 2: Run test to verify it fails**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest#cleanupIdleAgentsEvictsExpiredCachedAgents" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

- [ ] **Step 3: Implement scheduled cleanup**

Add import:

```java
import org.springframework.scheduling.annotation.Scheduled;
```

Add:

```java
@Scheduled(fixedDelayString = "${hh.agent.cleanup-interval:PT5M}")
public void cleanupIdleAgents() {
    long cutoff = System.currentTimeMillis() - agentRuntimeProperties.normalizedIdleTtl().toMillis();
    lastAccessTimes.forEach((cacheKey, lastAccess) -> {
        if (lastAccess.get() >= cutoff) {
            return;
        }
        int separator = cacheKey.lastIndexOf(':');
        if (separator <= 0 || separator == cacheKey.length() - 1) {
            return;
        }
        evictAgent(cacheKey.substring(0, separator), cacheKey.substring(separator + 1));
    });
}
```

- [ ] **Step 4: Run test to verify pass**

Run the command from Step 2.

- [ ] **Step 5: Commit**

```powershell
git add bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java
git commit -m "feat: expire idle cached agents"
```

---

### Task 7: Frontend Warmup Trigger

**Files:**
- Modify: `front/src/api/chat-room.ts`
- Modify: `front/src/pages/chat/index.tsx`

**Interfaces:**
- Produces: `warmupChatRoom(roomId: string): Promise<void>`.

- [ ] **Step 1: Add API function**

In `front/src/api/chat-room.ts`:

```ts
export async function warmupChatRoom(roomId: string) {
  await client.post(`/chat-rooms/${roomId}/warmup`, undefined, {
    headers: { [SILENT_ERROR_HEADER]: '1' },
  });
}
```

- [ ] **Step 2: Trigger warmup from chat page**

Update import:

```ts
  warmupChatRoom,
```

Add effect after the room reset/fetch effects:

```tsx
  useEffect(() => {
    if (!roomId) {
      return;
    }
    warmupChatRoom(roomId).catch(() => undefined);
  }, [roomId]);
```

- [ ] **Step 3: Run frontend build**

Run:

```powershell
cd front
npm run build
```

Expected: TypeScript and Vite build complete successfully.

- [ ] **Step 4: Commit**

```powershell
git add front/src/api/chat-room.ts front/src/pages/chat/index.tsx
git commit -m "feat: warm up agents when opening chat rooms"
```

---

### Task 8: Full Verification

**Files:**
- Verify only; no planned source edits.

**Interfaces:**
- Confirms all backend and frontend changes work together.

- [ ] **Step 1: Run backend related tests**

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest,ChatRoomServiceImplTest,ChatRoomControllerTest,AgentServiceImplTest,PropertiesTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: all selected tests pass with `Failures: 0, Errors: 0`.

- [ ] **Step 2: Run frontend build**

```powershell
cd front
npm run build
```

Expected: build exits 0.

- [ ] **Step 3: Check diff hygiene**

```powershell
git diff --check
git status --short
```

Expected: no whitespace errors; only intentional files are modified or the branch is clean after commits.

- [ ] **Step 4: Manual browser verification**

Start backend:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am spring-boot:run
```

Start frontend in another terminal:

```powershell
cd front
npm run dev
```

Open the Vite URL printed by `npm run dev`, navigate to `/console/chat/:roomId`, check that `POST /chat-rooms/{id}/warmup` returns quickly in the browser network panel, send the first message, interrupt an active reply, and confirm the response starts without a repeated agent-build delay.
