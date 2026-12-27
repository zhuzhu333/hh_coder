import { describe, expect, it } from 'vitest';
import type { ChatMessageVO } from '@/api/app';
import {
  hasAgentMessageForRun,
  mergeAppMessages,
  summarizePrompt,
  toolCallsForMessage,
} from '@/lib/messages';

function message(partial: Partial<ChatMessageVO>): ChatMessageVO {
  return {
    id: 'm',
    senderType: 'USER',
    senderId: 'u1',
    content: '',
    ...partial,
  };
}

describe('mergeAppMessages', () => {
  it('appends an optimistic user bubble while the run has not been persisted yet', () => {
    const merged = mergeAppMessages(
      [message({ id: 'old', senderType: 'AGENT', content: '旧回复', runId: 'run-old' })],
      { runId: 'run-new', prompt: '把主题改成深色', createdAt: '2026-12-25T01:00:00Z' },
    );
    expect(merged).toHaveLength(2);
    expect(merged[1]).toMatchObject({
      senderType: 'USER',
      content: '把主题改成深色',
      runId: 'run-new',
      id: 'optimistic-run-new',
    });
  });

  it('hides the optimistic bubble once the persisted message for the same runId arrives', () => {
    const server = [message({ id: 'real', senderType: 'USER', content: '把主题改成深色', runId: 'run-new' })];
    const merged = mergeAppMessages(server, {
      runId: 'run-new',
      prompt: '把主题改成深色',
      createdAt: '2026-12-25T01:00:00Z',
    });
    expect(merged).toHaveLength(1);
    expect(merged[0].id).toBe('real');
  });

  it('keeps an optimistic bubble for a new run with the same prompt text', () => {
    const server = [message({ id: 'first', senderType: 'USER', content: '重新生成', runId: 'run-1' })];
    const merged = mergeAppMessages(server, {
      runId: 'run-2',
      prompt: '重新生成',
      createdAt: '2026-12-25T01:01:00Z',
    });
    expect(merged.map((item) => item.id)).toEqual(['first', 'optimistic-run-2']);
  });

  it('returns the server list untouched without an optimistic message', () => {
    const server = [message({ id: 'a' })];
    expect(mergeAppMessages(server, null)).toBe(server);
  });

  it('carries attachments and capabilities from the optimistic message into the merged user message', () => {
    const attachments = [{ id: 'att-1', fileName: '参考图.png', mimeType: 'image/png', sizeBytes: 1024 }];
    const capabilities = {
      skills: [{ id: 'sk-1', name: 'trip-map-builder' }],
      mcpConfigs: [{ id: 'mcp-1', name: '行情' }],
    };
    const optimistic = {
      runId: 'run-9',
      prompt: '带图与能力',
      createdAt: '2026-12-26T01:00:00Z',
      attachments,
      capabilities,
    };
    const merged = mergeAppMessages([], optimistic);
    expect(merged).toHaveLength(1);
    expect(merged[0]).toMatchObject({
      senderType: 'USER',
      content: '带图与能力',
      runId: 'run-9',
      id: 'optimistic-run-9',
      attachments,
      capabilities,
    });

    // Dedupe by runId still hides the optimistic bubble once persisted.
    const persisted = message({
      id: 'real',
      senderType: 'USER',
      content: '带图与能力',
      runId: 'run-9',
      attachments,
      capabilities,
    });
    const afterPersist = mergeAppMessages([persisted], optimistic);
    expect(afterPersist).toHaveLength(1);
    expect(afterPersist[0].id).toBe('real');
    expect(afterPersist[0].attachments).toEqual(attachments);
    expect(afterPersist[0].capabilities).toEqual(capabilities);
  });

  it('defaults attachments and capabilities to null when the optimistic message has none', () => {
    const merged = mergeAppMessages([], {
      runId: 'run-plain',
      prompt: '普通需求',
      createdAt: '2026-12-26T01:00:00Z',
    });
    expect(merged[0].attachments).toBeNull();
    expect(merged[0].capabilities).toBeNull();
  });
});

describe('agent message helpers', () => {
  it('detects a persisted agent message for a finished run', () => {
    const messages = [
      message({ id: 'u', senderType: 'USER', runId: 'run-1', content: 'hi' }),
      message({ id: 'a', senderType: 'AGENT', runId: 'run-1', content: '完成' }),
    ];
    expect(hasAgentMessageForRun(messages, 'run-1')).toBe(true);
    expect(hasAgentMessageForRun(messages, 'run-2')).toBe(false);
    expect(hasAgentMessageForRun(messages, null)).toBe(false);
    expect(
      hasAgentMessageForRun([message({ id: 'a2', senderType: 'AGENT', runId: 'run-3', content: '', toolEvents: '' })], 'run-3'),
    ).toBe(false);
  });

  it('extracts tool cards from persisted toolEvents', () => {
    const calls = toolCallsForMessage(
      message({
        id: 'a',
        senderType: 'AGENT',
        toolEvents: JSON.stringify([
          { type: 'tool_use', payload: { tool: 'app_verify', toolCallId: 't1', summary: '验证构建' } },
          { type: 'tool_result', payload: { tool: 'app_verify', toolCallId: 't1', ok: true, durationMs: 400 } },
        ]),
      }),
    );
    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ tool: 'app_verify', status: 'ok', durationMs: 400 });
  });

  it('summarizes long prompts for the run history', () => {
    expect(summarizePrompt('  做一个   2048  ')).toBe('做一个 2048');
    expect(summarizePrompt('')).toBe('未填写需求');
    expect(summarizePrompt('a'.repeat(50), 10)).toHaveLength(11);
  });
});
