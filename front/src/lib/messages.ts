import type { AppAttachmentVO, AppCapabilitySnapshot, ChatMessageVO } from '@/api/app';
import { parseToolEvents, type ToolCallState } from './app-events';

export { parseToolEvents };

export interface OptimisticUserMessage {
  runId: string | null;
  prompt: string;
  createdAt: string;
  /** Images sent with this run (shown immediately in the optimistic bubble). */
  attachments?: AppAttachmentVO[] | null;
  /** Skill / MCP mounts applied to this run. */
  capabilities?: AppCapabilitySnapshot | null;
}

/**
 * Merge server-persisted messages with the optimistic user message for a run
 * that was just submitted. The optimistic bubble disappears as soon as the
 * server message for the same runId arrives (or after a refresh).
 */
export function mergeAppMessages(
  server: ChatMessageVO[],
  optimistic: OptimisticUserMessage | null,
): ChatMessageVO[] {
  if (!optimistic) {
    return server;
  }
  const alreadyPersisted = server.some((message) => {
    if (message.senderType !== 'USER') {
      return false;
    }
    if (optimistic.runId) {
      return message.runId === optimistic.runId;
    }
    return !message.runId && (message.content ?? '') === optimistic.prompt;
  });
  if (alreadyPersisted) {
    return server;
  }
  const optimisticMessage: ChatMessageVO = {
    id: `optimistic-${optimistic.runId ?? 'pending'}`,
    senderType: 'USER',
    senderId: 'me',
    senderName: '我',
    content: optimistic.prompt,
    runId: optimistic.runId,
    createTime: optimistic.createdAt,
    attachments: optimistic.attachments ?? null,
    capabilities: optimistic.capabilities ?? null,
  };
  return [...server, optimisticMessage];
}

/** True when a persisted agent message already covers the given run. */
export function hasAgentMessageForRun(messages: ChatMessageVO[], runId: string | null | undefined): boolean {
  if (!runId) {
    return false;
  }
  return messages.some(
    (message) => message.senderType === 'AGENT' && message.runId === runId && Boolean((message.content ?? '').trim() || (message.toolEvents ?? '').trim()),
  );
}

/** Tool cards for a persisted message: `toolEvents` is a JSON string or array. */
export function toolCallsForMessage(message: ChatMessageVO): ToolCallState[] {
  return parseToolEvents(message.toolEvents);
}

/** Prompt text for a run; trimmed, single-line preview helper. */
export function summarizePrompt(prompt: string | null | undefined, maxLength = 36): string {
  const text = (prompt ?? '').trim().replace(/\s+/g, ' ');
  if (!text) {
    return '未填写需求';
  }
  return text.length > maxLength ? `${text.slice(0, maxLength)}…` : text;
}
