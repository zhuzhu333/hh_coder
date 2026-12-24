import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import type { ChatMessageVO } from '@/api/app';
import { MessageList, type LiveAgentBubble } from '@/components/app/MessageList';

const userMessage: ChatMessageVO = {
  id: 'u1',
  senderType: 'USER',
  senderId: 'me',
  content: '做一个可玩的 2048 网页游戏',
  runId: 'run-1',
  createTime: '2026-12-25T01:00:00Z',
};

const agentMessage: ChatMessageVO = {
  id: 'a1',
  senderType: 'AGENT',
  senderId: 'builder',
  content: '已完成 2048 小游戏，支持方向键与滑动操作。',
  runId: 'run-1',
  createTime: '2026-12-25T01:01:00Z',
  toolEvents: JSON.stringify([
    { type: 'tool_use', agentId: 'builder', payload: { tool: 'app_verify', toolCallId: 'c1', summary: '验证构建' } },
    { type: 'tool_result', agentId: 'builder', payload: { tool: 'app_verify', toolCallId: 'c1', ok: true, summary: '构建通过', durationMs: 1200 } },
    { type: 'tool_result', agentId: 'builder', payload: { tool: 'app_console', toolCallId: 'c2', ok: false, summary: '发现控制台错误' } },
  ]),
};

function liveBubble(partial: Partial<LiveAgentBubble> = {}): LiveAgentBubble {
  return {
    runId: 'run-2',
    status: 'RUNNING',
    phase: 'BUILDING',
    text: '',
    tools: [],
    waitingHint: '正在生成代码…',
    terminal: false,
    ...partial,
  };
}

describe('MessageList', () => {
  it('renders the empty hint before any conversation exists', () => {
    render(<MessageList messages={[]} liveBubble={null} />);
    expect(screen.getByTestId('messages-panel')).toBeInTheDocument();
    expect(screen.getByText('还没有构建对话')).toBeInTheDocument();
  });

  it('renders user and agent bubbles with persisted tool-call summary cards', () => {
    render(<MessageList messages={[userMessage, agentMessage]} liveBubble={null} />);

    const user = screen.getByTestId('message-user');
    expect(user).toHaveTextContent('做一个可玩的 2048 网页游戏');
    expect(user).toHaveAttribute('data-run-id', 'run-1');

    const agent = screen.getByTestId('message-agent');
    expect(agent).toHaveTextContent('应用构建师');
    expect(agent).toHaveTextContent('已完成 2048 小游戏');

    const toolCalls = screen.getAllByTestId('tool-call');
    expect(toolCalls).toHaveLength(2);
    expect(toolCalls[0]).toHaveAttribute('data-tool', 'app_verify');
    expect(toolCalls[0]).toHaveAttribute('data-status', 'ok');
    expect(toolCalls[0]).toHaveTextContent('验证构建');
    expect(toolCalls[0]).toHaveTextContent('构建通过');
    expect(toolCalls[0]).toHaveTextContent('1.2s');
    expect(toolCalls[1]).toHaveAttribute('data-tool', 'app_console');
    expect(toolCalls[1]).toHaveAttribute('data-status', 'error');
    expect(toolCalls[1]).toHaveTextContent('发现控制台错误');
  });

  it('shows a waiting state for the live run before any text arrives', () => {
    render(<MessageList messages={[userMessage]} liveBubble={liveBubble()} />);
    const live = screen.getAllByTestId('message-agent');
    expect(live).toHaveLength(1);
    expect(live[0]).toHaveAttribute('data-live', 'true');
    expect(live[0]).toHaveAttribute('data-run-id', 'run-2');
    expect(within(live[0]).getByText('正在生成代码…')).toBeInTheDocument();
    expect(within(live[0]).getByText('生成中')).toBeInTheDocument();
  });

  it('streams live text and tool cards while the run is running', () => {
    render(
      <MessageList
        messages={[userMessage]}
        liveBubble={liveBubble({
          text: '好的，我先创建项目结构',
          tools: [
            { id: 't1', tool: 'app_verify', summary: '执行构建检查', status: 'running', durationMs: null, resultSummary: null, startedAt: null, finishedAt: null },
          ],
        })}
      />,
    );
    const live = screen.getByTestId('message-agent');
    expect(live).toHaveTextContent('好的，我先创建项目结构');
    const tool = within(live).getByTestId('tool-call');
    expect(tool).toHaveAttribute('data-status', 'running');
    // a running tool with a summary shows the summary; without one it says 执行中
    expect(tool).toHaveTextContent('执行构建检查');
    expect(within(live).queryByText('正在生成代码…')).not.toBeInTheDocument();
  });

  it('does not show a spinner for a terminal live bubble with no output', () => {
    render(
      <MessageList
        messages={[]}
        liveBubble={liveBubble({ status: 'FAILED', terminal: true, text: '', tools: [] })}
      />,
    );
    const live = screen.getByTestId('message-agent');
    expect(live).toHaveTextContent('本次运行未产生文本回复');
    expect(within(live).queryByText('生成中')).not.toBeInTheDocument();
  });

  it('skips empty agent messages and renders system notes as plain text', () => {
    const messages: ChatMessageVO[] = [
      { id: 'empty-agent', senderType: 'AGENT', content: '   ', toolEvents: '' },
      { id: 'sys', senderType: 'SYSTEM', content: '系统提示：已保存版本 v1' },
    ];
    render(<MessageList messages={messages} liveBubble={null} />);
    expect(screen.queryByTestId('message-agent')).not.toBeInTheDocument();
    expect(screen.getByText('系统提示：已保存版本 v1')).toBeInTheDocument();
  });
});
