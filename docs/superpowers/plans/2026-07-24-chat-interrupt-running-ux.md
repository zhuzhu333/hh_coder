# Chat Interrupt Running UX Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make chat messages appear immediately, show an agent waiting/running state, and simplify interrupt into a stop button.

**Architecture:** Keep backend lifecycle logic in `AgentEngine`, with `ChatRoomServiceImpl.interrupt` delegating to stop-only interruption. Keep frontend orchestration in `ChatPage`, while `ChatView` remains the presentational composer/message-list surface. Fix tool output scroll by removing nested scrollable tool text blocks.

**Tech Stack:** Spring Boot, JUnit 5, Mockito, Reactor, React 18, TypeScript, Vite.

## Global Constraints

- Do not introduce new frontend dependencies.
- Backend `/chat-rooms/{id}/interrupt` is stop-only for the normal chat UI.
- Existing `interruptAndReplan` can remain for future explicit replan paths.
- Use existing API client and SSE event shapes.
- Keep UI copy concise and in Chinese where the existing chat UI uses Chinese.

---

### Task 1: Backend Stop-Only Interrupt

**Files:**
- Modify: `bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java`
- Modify: `bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java`
- Test: `bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java`
- Test: `bootstrap/src/test/java/com/hh/ai/chat/service/impl/ChatRoomServiceImplTest.java`

**Interfaces:**
- Consumes: `AgentEngine.interrupt(String roomId, String agentId, String message)`
- Produces: stop-only interrupt behavior for `ChatRoomServiceImpl.interrupt(...)`

- [ ] **Step 1: Write failing AgentEngine test**

Add `interruptStopsActiveStreamWithoutRestarting`:

```java
@Test
void interruptStopsActiveStreamWithoutRestarting() {
    AgentBuilder agentBuilder = mock(AgentBuilder.class);
    RoomSseHub roomSseHub = mock(RoomSseHub.class);
    ChatMessageMapper messageMapper = mock(ChatMessageMapper.class);
    HarnessAgent harnessAgent = mock(HarnessAgent.class);
    AgentStateStore stateStore = mock(AgentStateStore.class);
    AgentDO agent = AgentDO.builder().id("agent-1").userId("user-1").name("Planner").build();
    Sinks.Many<AgentEvent> activeStream = Sinks.many().unicast().onBackpressureBuffer();
    when(agentBuilder.build(agent, "room-1")).thenReturn(harnessAgent);
    when(harnessAgent.streamEvents(any(Msg.class), any(RuntimeContext.class))).thenReturn(activeStream.asFlux());
    AgentEngine engine = new AgentEngine(
            agentBuilder,
            new SseAdapter(),
            roomSseHub,
            messageMapper,
            new WorkspaceProperties(workspaceRoot.toString()),
            stateStore,
            new AgentRuntimeProperties(Duration.ofMinutes(30), Duration.ofMinutes(5)));

    engine.executeStream("room-1", agent, "hi");
    engine.interrupt("room-1", "agent-1", "");
    engine.executeStream("room-1", agent, "after stop");

    verify(harnessAgent).interrupt(any(UserMessage.class));
    verify(harnessAgent, timeout(1000).times(2)).streamEvents(any(Msg.class), any(RuntimeContext.class));
    verify(agentBuilder, times(1)).build(agent, "room-1");
}
```

- [ ] **Step 2: Write failing ChatRoomService test**

Update `interruptDelegatesReplanToTargetAgentWithLatestInstruction` to expect:

```java
verify(agentEngine).interrupt("room-1", "agent-1", "I meant blue background");
verify(agentEngine, never()).interruptAndReplan(eq("room-1"), eq(agent), any());
```

- [ ] **Step 3: Run red tests**

Run:

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest#interruptStopsActiveStreamWithoutRestarting,ChatRoomServiceImplTest#interruptDelegatesReplanToTargetAgentWithLatestInstruction" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: fail because `AgentEngine.interrupt` does not dispose active stream and `ChatRoomServiceImpl` still calls `interruptAndReplan`.

- [ ] **Step 4: Implement stop-only behavior**

In `AgentEngine.interrupt`, remove the active stream for the cache key, dispose it, then call `harnessAgent.interrupt(...)` if cached.

In `ChatRoomServiceImpl.interrupt`, call:

```java
agentEngine.interrupt(room.getId(), targetAgent.getId(), message);
```

- [ ] **Step 5: Run green tests and commit**

Run the command from Step 3. Expected: all selected tests pass.

Commit:

```powershell
git add bootstrap/src/main/java/com/hh/ai/engine/AgentEngine.java bootstrap/src/main/java/com/hh/ai/chat/service/impl/ChatRoomServiceImpl.java bootstrap/src/test/java/com/hh/ai/engine/AgentEngineTest.java bootstrap/src/test/java/com/hh/ai/chat/service/impl/ChatRoomServiceImplTest.java
git commit -m "feat: stop running chat agent on interrupt"
```

### Task 2: Immediate User Message and Running Stop Button

**Files:**
- Modify: `front/src/pages/chat/index.tsx`
- Modify: `front/src/pages/chat/ChatView.tsx`

**Interfaces:**
- Consumes: `onSend(content: string, agentIds: string[]): Promise<void>`
- Consumes: `onInterrupt(agentId: string, message: string): Promise<void>`
- Produces: `pendingUserMessages`, `waitingAgentIds`, `runningAgentIds`, and a stop-button UI.

- [ ] **Step 1: Add local state in ChatPage**

Add:

```ts
const [pendingUserMessages, setPendingUserMessages] = useState<ChatMessageVO[]>([]);
const [waitingAgentIds, setWaitingAgentIds] = useState<string[]>([]);
const runningAgentIds = useMemo(
  () => Array.from(new Set([...waitingAgentIds, ...Object.keys(streaming), ...Object.keys(streamingToolEvents)])),
  [streaming, streamingToolEvents, waitingAgentIds],
);
```

- [ ] **Step 2: Make handleSend optimistic**

Before awaiting `sendMessage`, append a local user message and set waiting agent ids to selected agents or all invited room agents.

- [ ] **Step 3: Clear waiting state from SSE**

On `agent_start`, remove the agent from `waitingAgentIds`. On `agent_end` and `error`, remove the agent from `waitingAgentIds` and refresh messages quietly.

- [ ] **Step 4: Add stop handler**

Add `handleStopRunning` that calls `interruptAgent(roomId, agentId, '')` for each running agent and clears waiting ids for those agents.

- [ ] **Step 5: Pass new props to ChatView**

Pass `pendingUserMessages`, `waitingAgentIds`, `runningAgentIds`, and `onStopRunning`.

- [ ] **Step 6: Update ChatView UI**

Render `pendingUserMessages` immediately after persisted messages. Render waiting bubbles for `waitingAgentIds`. Disable textarea while `runningAgentIds.length > 0`. Change the send button to show `正在运行` and call `onStopRunning` when running.

- [ ] **Step 7: Build frontend and commit**

Run:

```powershell
npm run build
```

Expected: TypeScript and Vite build pass.

Commit:

```powershell
git add front/src/pages/chat/index.tsx front/src/pages/chat/ChatView.tsx
git commit -m "feat: show pending chat state while agent runs"
```

### Task 3: Tool Output Scroll Behavior

**Files:**
- Modify: `front/src/pages/chat/MessageBubble.tsx`

**Interfaces:**
- Consumes: `liveToolEvents?: GraphNodeResponse[]`
- Produces: tool cards that do not trap outer chat scrolling.

- [ ] **Step 1: Remove nested scroll containers**

Change tool text blocks from:

```ts
maxHeight: 220,
overflow: 'auto',
```

to bounded non-scroll trapping blocks:

```ts
maxHeight: 220,
overflow: 'hidden',
```

Apply the same to result blocks.

- [ ] **Step 2: Build frontend and commit**

Run:

```powershell
npm run build
```

Expected: TypeScript and Vite build pass.

Commit:

```powershell
git add front/src/pages/chat/MessageBubble.tsx
git commit -m "fix: let chat list own tool output scrolling"
```

### Task 4: Full Verification

**Files:**
- Verify only.

**Interfaces:**
- Consumes: all prior tasks.
- Produces: final verified branch state.

- [ ] **Step 1: Run backend tests**

```powershell
$env:JAVA_HOME='F:\jdk\jdk21'; $env:Path='F:\jdk\jdk21\bin;G:\maven\apache-maven-3.9.15\bin;' + $env:Path; mvn -pl bootstrap -am "-Dtest=AgentEngineTest,ChatRoomServiceImplTest,ChatRoomControllerTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Expected: all selected backend tests pass.

- [ ] **Step 2: Run frontend build**

```powershell
cd front
npm run build
```

Expected: build passes.

- [ ] **Step 3: Check git diff**

```powershell
git diff --check
git status --short
```

Expected: no whitespace errors. Only pre-existing untracked files may remain.
