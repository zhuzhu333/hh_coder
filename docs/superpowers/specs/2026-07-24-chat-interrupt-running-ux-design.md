# Chat Interrupt Running UX Design

Date: 2026-07-24
Status: Approved

## Goals

Make chat feel immediate and controllable while an agent is running:

- Tool-call output should stream inside the message bubble without trapping the main chat scroll.
- While an agent is responding, the send button becomes a running/stop button. New chat sends are disabled until the current run stops or finishes.
- Sending a message should immediately show the user's message and a waiting agent state before the first streamed token arrives.

## Backend Behavior

`POST /chat-rooms/{id}/interrupt` becomes the simple stop path for active output:

- Validate the room and target agent as today.
- Call `AgentEngine.interrupt(roomId, agentId, message)`.
- `AgentEngine.interrupt` emits a system event, disposes the active stream for that agent, and calls `HarnessAgent.interrupt(...)` on the cached agent.
- It does not persist a user intervention and does not restart/replan automatically.

The existing `interruptAndReplan` method can remain for tests or future explicit replan flows, but the chat controller path should use the stop-only behavior.

## Frontend Behavior

`ChatPage` tracks local pending user messages and pending agent states:

- `handleSend` appends a local user message before awaiting the send API.
- The send button switches to a running/stop state as soon as the local send begins.
- Target agents show a waiting message until SSE events arrive.
- On `agent_start`, waiting state is replaced by an empty streaming bubble.
- On `text_delta`, streamed content fills the bubble.
- On `agent_end`, messages are refreshed quietly from the backend and local pending state is cleared.

When any agent is active or waiting:

- The textarea is disabled.
- Pressing Enter does not send another chat message.
- Clicking the running/stop button calls `/interrupt` for the active target agent and clears waiting/streaming state when the stream ends or stops.

For multiple selected target agents, the stop button interrupts all currently active or waiting target agents.

## Tool Output Scroll

Tool-call cards should not create nested scroll traps. They should render within bounded, wrapped blocks that let the outer message list own scrolling. Long tool input/result content may be visually capped inside the bubble, but wheel scrolling should continue moving the main chat list.

## Verification

Backend tests cover:

- Controller/service interrupt delegates to stop-only `AgentEngine.interrupt`.
- `AgentEngine.interrupt` disposes the active stream and calls `HarnessAgent.interrupt` without starting a new stream.

Frontend verification covers:

- TypeScript build succeeds.
- Manual browser smoke test for immediate local user message, waiting state, running/stop button, and chat-list scrolling over tool output.
