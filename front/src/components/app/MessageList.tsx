'use client';

import { useEffect, useRef } from 'react';
import { CheckCircle2, Loader2, XCircle } from 'lucide-react';
import { appAttachmentUrl, type ChatMessageVO } from '@/api/app';
import { formatClockTime, formatDuration } from '@/lib/format';
import { toolLabel, type ToolCallState } from '@/lib/app-events';
import { toolCallsForMessage } from '@/lib/messages';

export interface LiveAgentBubble {
  runId: string;
  status: string | null;
  phase: string | null;
  text: string;
  tools: ToolCallState[];
  waitingHint: string;
  terminal: boolean;
}

interface MessageListProps {
  messages: ChatMessageVO[];
  liveBubble: LiveAgentBubble | null;
  emptyHint?: string;
  /** App id used to build authenticated attachment preview URLs. */
  appId?: string;
}

export function ToolCallCard({ call }: { call: ToolCallState }) {
  const running = call.status === 'running';
  const failed = call.status === 'error';
  const detail = running
    ? call.summary || '执行中…'
    : call.resultSummary || call.summary || (failed ? '执行失败' : '已完成');
  const label = toolLabel(call.tool);
  const cardTitle = detail ? `${label}：${detail}` : label;
  return (
    <div
      className={`tool-card${failed ? ' tool-card-error' : ''}${running ? ' tool-card-running' : ''}`}
      data-testid="tool-call"
      data-tool={call.tool}
      data-status={call.status}
      tabIndex={0}
      title={cardTitle}
    >
      <span className="tool-card-icon" aria-hidden="true">
        {running ? (
          <Loader2 size={14} className="spin" />
        ) : failed ? (
          <XCircle size={14} />
        ) : (
          <CheckCircle2 size={14} />
        )}
      </span>
      <span className="tool-card-main">
        <span className="tool-card-name">{label}</span>
        <span className="tool-card-detail">{detail}</span>
      </span>
      {call.durationMs !== null ? <span className="tool-card-duration">{formatDuration(call.durationMs)}</span> : null}
    </div>
  );
}

function AgentAvatar() {
  return (
    <span className="msg-avatar" aria-hidden="true">
      构
    </span>
  );
}

function UserMessage({ message, appId }: { message: ChatMessageVO; appId?: string }) {
  const attachments = Array.isArray(message.attachments) ? message.attachments : [];
  const skills = Array.isArray(message.capabilities?.skills) ? message.capabilities.skills : [];
  const mcpConfigs = Array.isArray(message.capabilities?.mcpConfigs) ? message.capabilities.mcpConfigs : [];
  const hasCapabilities = skills.length > 0 || mcpConfigs.length > 0;
  const content = message.content ?? '';
  const hasAttachments = attachments.length > 0;
  return (
    <div className="msg msg-user" data-testid="message-user" data-run-id={message.runId ?? undefined}>
      <div className="msg-body">
        <div className="msg-meta">
          <span className="msg-role">你</span>
          {message.createTime ? <span className="msg-time">{formatClockTime(message.createTime)}</span> : null}
        </div>
        {hasAttachments ? (
          <div className="msg-attachments" data-testid="message-attachments">
            {attachments.map((attachment) => (
              <a
                key={attachment.id}
                className="msg-attachment"
                href={appAttachmentUrl(appId ?? '', attachment.id)}
                target="_blank"
                rel="noopener noreferrer"
                referrerPolicy="no-referrer"
                title={attachment.fileName}
              >
                <img
                  data-testid="message-attachment"
                  src={appAttachmentUrl(appId ?? '', attachment.id)}
                  alt={attachment.fileName}
                  referrerPolicy="no-referrer"
                />
              </a>
            ))}
          </div>
        ) : null}
        {hasCapabilities ? (
          <div className="msg-capabilities" data-testid="message-capabilities">
            {skills.map((item) => (
              <span
                key={`skill-${item.id}`}
                className="msg-capability-chip"
                data-testid="message-capability-chip"
                data-kind="skill"
                title={`Skill · ${item.name}`}
              >
                Skill · {item.name}
              </span>
            ))}
            {mcpConfigs.map((item) => (
              <span
                key={`mcp-${item.id}`}
                className="msg-capability-chip"
                data-testid="message-capability-chip"
                data-kind="mcp"
                title={`MCP · ${item.name}`}
              >
                MCP · {item.name}
              </span>
            ))}
          </div>
        ) : null}
        {content.trim() || (!hasAttachments && !hasCapabilities) ? (
          <div className="msg-bubble msg-bubble-user">{content}</div>
        ) : null}
      </div>
      <span className="msg-avatar msg-avatar-user" aria-hidden="true">
        {(message.senderName ?? '我').trim().charAt(0).toUpperCase() || '我'}
      </span>
    </div>
  );
}

function AgentMessage({ message }: { message: ChatMessageVO }) {
  const content = (message.content ?? '').trim();
  const tools = toolCallsForMessage(message);
  if (!content && tools.length === 0) {
    return null;
  }
  return (
    <div className="msg msg-agent" data-testid="message-agent" data-run-id={message.runId ?? undefined}>
      <AgentAvatar />
      <div className="msg-body">
        <div className="msg-meta">
          <span className="msg-role">应用构建师</span>
          {message.createTime ? <span className="msg-time">{formatClockTime(message.createTime)}</span> : null}
        </div>
        {tools.length > 0 ? (
          <div className="tool-calls" aria-label="工具调用记录">
            {tools.map((call) => (
              <ToolCallCard key={call.id} call={call} />
            ))}
          </div>
        ) : null}
        {content ? <div className="msg-bubble msg-bubble-agent">{content}</div> : null}
      </div>
    </div>
  );
}

function LiveAgentMessage({ bubble }: { bubble: LiveAgentBubble }) {
  const hasText = Boolean(bubble.text.trim());
  const waiting = !hasText && bubble.tools.length === 0;
  return (
    <div className="msg msg-agent msg-live" data-testid="message-agent" data-live="true" data-run-id={bubble.runId}>
      <AgentAvatar />
      <div className="msg-body">
        <div className="msg-meta">
          <span className="msg-role">应用构建师</span>
          {!bubble.terminal ? (
            <span className="msg-live-tag">
              <span className="dot dot-active pulse" aria-hidden="true" />
              生成中
            </span>
          ) : null}
        </div>
        {bubble.tools.length > 0 ? (
          <div className="tool-calls" aria-label="工具调用记录">
            {bubble.tools.map((call) => (
              <ToolCallCard key={call.id} call={call} />
            ))}
          </div>
        ) : null}
        {hasText ? <div className="msg-bubble msg-bubble-agent">{bubble.text}</div> : null}
        {waiting || (!bubble.terminal && !hasText) ? (
          <div className="live-waiting" role="status">
            {!bubble.terminal ? <Loader2 size={14} className="spin" aria-hidden="true" /> : null}
            <span>{bubble.terminal ? '本次运行未产生文本回复' : bubble.waitingHint}</span>
          </div>
        ) : null}
      </div>
    </div>
  );
}

/**
 * Conversation stream for the workbench build panel: user bubbles, agent
 * bubbles, persisted tool-call summaries and the live streaming bubble for the
 * active run.
 */
export function MessageList({ messages, liveBubble, emptyHint, appId }: MessageListProps) {
  const listRef = useRef<HTMLDivElement | null>(null);

  useEffect(() => {
    const node = listRef.current;
    if (!node) {
      return;
    }
    node.scrollTop = node.scrollHeight;
  }, [messages, liveBubble?.text, liveBubble?.tools.length, liveBubble?.status, liveBubble?.terminal]);

  return (
    <div className="messages" data-testid="messages-panel" ref={listRef} aria-label="构建对话">
      {messages.length === 0 && !liveBubble ? (
        <div className="messages-empty" data-testid="messages-empty">
          <span className="messages-empty-mark" aria-hidden="true">
            构
          </span>
          <p className="messages-empty-title">还没有构建对话</p>
          <p className="messages-empty-desc">
            {emptyHint ?? '在下方描述你想构建或修改的内容，应用构建师会开始工作。'}
          </p>
        </div>
      ) : null}
      {messages.map((message) => {
        if (message.senderType === 'USER') {
          return <UserMessage key={message.id} message={message} appId={appId} />;
        }
        if (message.senderType === 'AGENT') {
          return <AgentMessage key={message.id} message={message} />;
        }
        if (message.content?.trim()) {
          return (
            <div className="msg msg-system" key={message.id}>
              {message.content}
            </div>
          );
        }
        return null;
      })}
      {liveBubble ? <LiveAgentMessage bubble={liveBubble} /> : null}
    </div>
  );
}
