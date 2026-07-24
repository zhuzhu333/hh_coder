# Agent Warmup And TTL Design

Date: 2026-07-24
Status: Approved for implementation planning

## Problem

The chat experience is not smooth because `HarnessAgent` instances are currently created on demand when a user sends a message or interrupts an active run. Building an agent can load model configuration, prepare workspace directories, initialize sandbox state, and attach middleware. That work sits directly on the user path, so the first message after opening a room can appear delayed, and interrupt handling can feel sticky.

The target behavior is a chat room that feels ready when opened: the room's agents should be warmed up in the background, reused across messages, and released after they are no longer active.

## Selected Approach

Use current-room warmup with an idle TTL.

When a user opens a chat room, the frontend asks the backend to warm up the room's invited agents. The backend initializes those agents asynchronously and stores them in the existing `{roomId}:{agentId}` cache. Message send and interrupt paths then reuse the cached agent instead of rebuilding it. Each cached agent records a last-access timestamp. A scheduled cleanup task closes agents whose last access is older than the configured TTL.

The default TTL should be 30 minutes.

## API Changes

Add:

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/chat-rooms/{id}/warmup` | Asynchronously initialize invited agents for the current room. |

The response should return immediately after ownership and room validation. Warmup failures should be logged and surfaced through SSE as an `error` event when the room has an active stream subscriber. A failed warmup must not prevent the user from sending a message later; `send` remains able to build on demand as a fallback.

## Backend Design

### ChatRoomService

Add `warmup(String roomId)` to `ChatRoomService`.

`ChatRoomServiceImpl.warmup` should:

- load the owned room;
- resolve current invited agents;
- call `AgentEngine.warmup(room.getId(), agents)`;
- return without waiting for agent construction.

`stream(String roomId)` must not be the primary warmup trigger. The primary trigger is the explicit frontend warmup call after the room is selected.

### AgentEngine

Keep `agents` as the long-lived room-agent cache.

Add metadata:

- `lastAccessTimes: Map<String, AtomicLong>` or equivalent, keyed by `{roomId}:{agentId}`;
- a configurable TTL, default 30 minutes;
- a scheduled cleanup method that closes and evicts idle agents.

Add methods:

- `warmup(String roomId, List<AgentDO> agents)`;
- `warmup(String roomId, AgentDO agent)`;
- `evictAgent(String roomId, String agentId)`.

Warmup should use `computeIfAbsent` or a guarded in-flight future so concurrent warmup/send calls for the same key do not build duplicate agents.

Every successful use of an agent should refresh `lastAccessTime`:

- warmup completion;
- `executeStream`;
- `interruptAndReplan`;
- direct `interrupt`.

### Message Send

`executeStream` should reuse the cached warm agent. If warmup has not completed or never happened, it may still build the agent on demand. This preserves reliability while making the common path fast.

If an existing stream is active for the same room-agent, the previous stream may still be disposed before the new one starts, matching current behavior.

### Interrupt

Interrupt should reuse the existing warm agent instead of removing it from the cache and rebuilding it.

Expected flow:

1. Emit a system interrupt event.
2. Dispose the active stream for that room-agent.
3. Call `harnessAgent.interrupt(new UserMessage(message))` asynchronously or in a bounded non-blocking path.
4. Persist the user intervention.
5. Start a replacement stream on the same cached agent using the latest intervention prompt.

Rapid consecutive interrupts must keep the existing latest-wins behavior. The current replan version guard should remain or be adapted so older background replans cannot start after a newer intervention.

The agent should only be evicted on explicit lifecycle events or TTL expiry, not as a normal interrupt step.

### Explicit Eviction

Evict immediately when:

- a room is deleted;
- room messages are cleared and session state is cleared;
- an agent is removed from a room;
- an agent's model, skill, prompt, MCP config, or other build-time configuration changes.

For room-agent updates, agents removed from the room should be evicted. Newly added agents should be warmed up for the current room.

## Frontend Design

Add `warmupChatRoom(roomId)` to `front/src/api/chat-room.ts`.

In `front/src/pages/chat/index.tsx`, when `roomId` changes and messages are fetched, call warmup in the background. It should not block rendering history or the input box. Errors should not interrupt the visible page; normal send remains a fallback.

Suggested behavior:

- Select room.
- Reset local streaming state.
- Fetch room messages.
- Fire-and-forget `warmupChatRoom(roomId)`.
- User can type immediately.

If the user sends before warmup completes, the backend build guard should make send wait for or join the in-flight initialization instead of launching a duplicate build.

## Configuration

Add application configuration in the first implementation:

```yaml
hh:
  agent:
    idle-ttl: PT30M
    cleanup-interval: PT5M
```

Tests may instantiate `AgentEngine` with explicit TTL and cleanup values so idle eviction can be verified without waiting for real time.

## Testing

Backend unit tests:

- warmup builds room agents before the first message;
- send reuses a warmed agent and does not rebuild;
- concurrent warmup and send do not build duplicate agents;
- interrupt reuses the cached agent and does not evict/rebuild it;
- rapid interrupts remain latest-wins;
- TTL cleanup evicts and closes idle agents;
- explicit clear/delete/update evicts affected agents.

Frontend tests, if the local setup supports them:

- selecting a room calls warmup without blocking message fetch;
- warmup failure does not prevent typing or sending.

Manual verification:

1. Open a chat room with an invited agent.
2. Confirm the warmup request returns quickly.
3. Send the first message and confirm it reaches the chat immediately.
4. Interrupt an active reply and confirm the request returns quickly and the same agent continues with the latest instruction.
5. Leave the room idle past TTL and confirm the backend evicts the cached agent.

## Risks And Mitigations

Long-lived agents can consume memory or sandbox resources. The idle TTL and explicit eviction points limit that.

Concurrent warmup/send/interrupt paths can race. Use a per-key in-flight build guard and keep the latest-wins replan version.

Warmup can fail because model configuration, sandbox setup, or filesystem preparation fails. Log failures, emit SSE errors when possible, and preserve send-time fallback.

Reusing an agent after interrupt may preserve useful room context, but it also means build-time config changes require explicit eviction. Agent update and room-agent update paths must clear affected cached instances.
