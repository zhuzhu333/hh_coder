import { describe, expect, it } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import { appAttachmentUrl, type ChatMessageVO } from '@/api/app';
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
    expect(screen.getByTestId('messages-empty')).toBeInTheDocument();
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

  it('renders user message attachments and capability chips when present, and leaves plain messages unchanged', () => {
    const withMedia: ChatMessageVO = {
      ...userMessage,
      id: 'u-media',
      content: '参考图片并挂载能力后修改',
      attachments: [
        { id: 'att-1', fileName: '参考图.png', mimeType: 'image/png', sizeBytes: 1024 },
        { id: 'att-2', fileName: '截图.webp', mimeType: 'image/webp', sizeBytes: 2048 },
      ],
      capabilities: {
        skills: [{ id: 'sk-1', name: 'trip-map-builder' }],
        mcpConfigs: [{ id: 'mcp-1', name: '行情' }],
      },
    };
    render(<MessageList appId="app-1" messages={[withMedia]} liveBubble={null} />);

    const user = screen.getByTestId('message-user');
    const grid = within(user).getByTestId('message-attachments');
    const images = within(grid).getAllByTestId('message-attachment');
    expect(images).toHaveLength(2);
    expect(images[0]).toHaveAttribute('alt', '参考图.png');
    expect(images[0]).toHaveAttribute('src', appAttachmentUrl('app-1', 'att-1'));
    expect(images[1]).toHaveAttribute('alt', '截图.webp');
    expect(images[1]).toHaveAttribute('src', appAttachmentUrl('app-1', 'att-2'));

    const capabilities = within(user).getByTestId('message-capabilities');
    const chips = within(capabilities).getAllByTestId('message-capability-chip');
    expect(chips.map((chip) => chip.textContent)).toEqual(['Skill · trip-map-builder', 'MCP · 行情']);
    expect(chips[0]).toHaveAttribute('data-kind', 'skill');
    expect(chips[1]).toHaveAttribute('data-kind', 'mcp');
    expect(user).toHaveTextContent('参考图片并挂载能力后修改');
  });

  it('keeps plain user messages free of attachment / capability containers', () => {
    render(<MessageList appId="app-1" messages={[userMessage]} liveBubble={null} />);
    const user = screen.getByTestId('message-user');
    expect(within(user).queryByTestId('message-attachments')).not.toBeInTheDocument();
    expect(within(user).queryByTestId('message-capabilities')).not.toBeInTheDocument();
    expect(user).toHaveTextContent('做一个可玩的 2048 网页游戏');
  });

  it('gives tool cards keyboard focus and a title containing the tool label and full detail', () => {
    const longDetail =
      '写入 src/App.tsx 并整理组件结构：这是一段很长的工具结果摘要，用来确认悬停或键盘聚焦时能完整展示。';
    const message: ChatMessageVO = {
      ...agentMessage,
      id: 'a-long',
      toolEvents: JSON.stringify([
        { type: 'tool_use', payload: { tool: 'app_write_file', toolCallId: 'c1', summary: longDetail } },
        {
          type: 'tool_result',
          payload: { tool: 'app_write_file', toolCallId: 'c1', ok: true, summary: longDetail, durationMs: 900 },
        },
      ]),
    };
    render(<MessageList messages={[message]} liveBubble={null} />);
    const card = screen.getByTestId('tool-call');
    expect(card).toHaveAttribute('tabindex', '0');
    expect(card).toHaveAttribute('title', `写入文件：${longDetail}`);
    // The complete summary stays in the DOM; CSS clamps it until hover / focus.
    expect(within(card).getByText(longDetail)).toBeInTheDocument();
  });
});
