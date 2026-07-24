import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';
import { listAgents, type AgentVO } from '../../api/agent';
import {
  clearMessages,
  createChatRoom,
  deleteChatRoom,
  interruptAgent,
  listChatRooms,
  listMessages,
  sendMessage,
  updateRoomAgents,
  warmupChatRoom,
  type ChatMessageVO,
  type ChatRoomVO,
} from '../../api/chat-room';
import { useSSE, type GraphNodeResponse } from '../../hooks/useSSE';
import ChatView from './ChatView';
import RoomList from './RoomList';
import WorkspacePanel from './WorkspacePanel';

export default function ChatPage() {
  const { roomId } = useParams();
  const navigate = useNavigate();
  const [rooms, setRooms] = useState<ChatRoomVO[]>([]);
  const [agents, setAgents] = useState<AgentVO[]>([]);
  const [messages, setMessages] = useState<ChatMessageVO[]>([]);
  const [streaming, setStreaming] = useState<Record<string, string>>({});
  const [streamingToolEvents, setStreamingToolEvents] = useState<Record<string, GraphNodeResponse[]>>({});
  const [pendingUserMessages, setPendingUserMessages] = useState<ChatMessageVO[]>([]);
  const [waitingAgentIds, setWaitingAgentIds] = useState<string[]>([]);
  const [pendingInterruptMessages, setPendingInterruptMessages] = useState<ChatMessageVO[]>([]);
  const pendingInterruptMessagesRef = useRef<ChatMessageVO[]>([]);
  const streamingBufferRef = useRef<Record<string, string>>({});
  const streamingSnapshotRef = useRef<Record<string, string>>({});
  const toolEventsBufferRef = useRef<Record<string, GraphNodeResponse[]>>({});
  const toolEventsSnapshotRef = useRef<Record<string, GraphNodeResponse[]>>({});
  const flushFrameRef = useRef<number | null>(null);
  const pendingReplanAgentIdsRef = useRef<Set<string>>(new Set());

  const currentRoom = useMemo(() => rooms.find((room) => room.id === roomId), [roomId, rooms]);
  const agentById = useMemo(() => new Map(agents.map((agent) => [agent.id, agent])), [agents]);
  const invitedAgents = useMemo(
    () => agents.filter((agent) => currentRoom?.agentIds.includes(agent.id)),
    [agents, currentRoom?.agentIds],
  );
  const runningAgentIds = useMemo(
    () => Array.from(new Set([...waitingAgentIds, ...Object.keys(streaming), ...Object.keys(streamingToolEvents)])),
    [streaming, streamingToolEvents, waitingAgentIds],
  );

  const fetchRooms = async () => {
    const [roomList, agentList] = await Promise.all([listChatRooms(), listAgents()]);
    setRooms(roomList);
    setAgents(agentList);
  };

  const fetchMessages = useCallback(async (options?: { silent?: boolean }) => {
    if (!roomId) {
      setMessages([]);
      setPendingUserMessages([]);
      setWaitingAgentIds([]);
      setPendingInterruptMessages([]);
      pendingInterruptMessagesRef.current = [];
      return;
    }
    setMessages(await listMessages(roomId, options));
    setPendingUserMessages([]);
    setPendingInterruptMessages([]);
    pendingInterruptMessagesRef.current = [];
  }, [roomId]);

  useEffect(() => {
    fetchRooms();
  }, []);

  useEffect(() => {
    fetchMessages();
  }, [fetchMessages]);

  useEffect(() => {
    if (!roomId) {
      return;
    }
    warmupChatRoom(roomId).catch(() => undefined);
  }, [roomId]);

  useEffect(() => {
    streamingBufferRef.current = {};
    streamingSnapshotRef.current = {};
    toolEventsBufferRef.current = {};
    toolEventsSnapshotRef.current = {};
    pendingReplanAgentIdsRef.current.clear();
    pendingInterruptMessagesRef.current = [];
    setPendingUserMessages([]);
    setWaitingAgentIds([]);
    setStreaming({});
    setStreamingToolEvents({});
    setPendingInterruptMessages([]);
    if (flushFrameRef.current !== null) {
      window.cancelAnimationFrame(flushFrameRef.current);
      flushFrameRef.current = null;
    }
  }, [roomId]);

  useEffect(
    () => () => {
      if (flushFrameRef.current !== null) {
        window.cancelAnimationFrame(flushFrameRef.current);
      }
    },
    [],
  );

  const flushStreamingBuffers = useCallback(() => {
    flushFrameRef.current = null;
    const textUpdates = streamingBufferRef.current;
    const toolUpdates = toolEventsBufferRef.current;
    streamingBufferRef.current = {};
    toolEventsBufferRef.current = {};

    if (Object.keys(textUpdates).length) {
      setStreaming((prev) => {
        const next = { ...prev };
        Object.entries(textUpdates).forEach(([agentId, text]) => {
          next[agentId] = `${next[agentId] ?? ''}${text}`;
        });
        return next;
      });
    }

    if (Object.keys(toolUpdates).length) {
      setStreamingToolEvents((prev) => {
        const next = { ...prev };
        Object.entries(toolUpdates).forEach(([agentId, events]) => {
          next[agentId] = [...(next[agentId] ?? []), ...events];
        });
        return next;
      });
    }
  }, []);

  const scheduleStreamingFlush = useCallback(() => {
    if (flushFrameRef.current !== null) {
      return;
    }
    flushFrameRef.current = window.requestAnimationFrame(flushStreamingBuffers);
  }, [flushStreamingBuffers]);

  const appendFinalizedStreamMessage = useCallback((agentId: string) => {
    if (!roomId) {
      return;
    }
    const content = streamingSnapshotRef.current[agentId] ?? '';
    const toolEvents = toolEventsSnapshotRef.current[agentId] ?? [];
    if (!content.trim() && toolEvents.length === 0) {
      return;
    }
    const agent = agentById.get(agentId);
    setMessages((prev) => [
      ...prev,
      {
        id: `local-agent-${agentId}-${Date.now()}`,
        roomId,
        senderType: 'AGENT',
        senderId: agentId,
        senderName: agent?.name ?? agentId,
        senderAvatar: agent?.avatarUrl,
        content,
        toolEvents: toolEvents.length ? JSON.stringify(toolEvents) : undefined,
        createTime: new Date().toISOString(),
      },
    ]);
  }, [agentById, roomId]);

  const movePendingInterruptIntoMessages = useCallback((agentId: string) => {
    const moving = pendingInterruptMessagesRef.current.filter((message) => message.senderId === agentId);
    if (!moving.length) {
      return;
    }
    const nextPending = pendingInterruptMessagesRef.current.filter((message) => message.senderId !== agentId);
    pendingInterruptMessagesRef.current = nextPending;
    setMessages((current) => [...current, ...moving]);
    setPendingInterruptMessages(nextPending);
  }, []);

  const clearStreamState = useCallback((agentId: string) => {
    setStreaming((prev) => {
      const next = { ...prev };
      delete next[agentId];
      return next;
    });
    setStreamingToolEvents((prev) => {
      const next = { ...prev };
      delete next[agentId];
      return next;
    });
    delete streamingBufferRef.current[agentId];
    delete streamingSnapshotRef.current[agentId];
    delete toolEventsBufferRef.current[agentId];
    delete toolEventsSnapshotRef.current[agentId];
  }, []);

  const handleEvent = useCallback(
    (event: GraphNodeResponse) => {
      if (event.type === 'agent_start') {
        setWaitingAgentIds((prev) => prev.filter((agentId) => agentId !== event.agentId));
        if (pendingReplanAgentIdsRef.current.has(event.agentId)) {
          appendFinalizedStreamMessage(event.agentId);
          movePendingInterruptIntoMessages(event.agentId);
          pendingReplanAgentIdsRef.current.delete(event.agentId);
        }
        streamingBufferRef.current[event.agentId] = '';
        streamingSnapshotRef.current[event.agentId] = '';
        toolEventsBufferRef.current[event.agentId] = [];
        toolEventsSnapshotRef.current[event.agentId] = [];
        setStreaming((prev) => ({ ...prev, [event.agentId]: '' }));
        setStreamingToolEvents((prev) => ({ ...prev, [event.agentId]: [] }));
      }
      if (event.type === 'text_delta') {
        const text = typeof event.payload.text === 'string' ? event.payload.text : '';
        streamingBufferRef.current[event.agentId] = `${streamingBufferRef.current[event.agentId] ?? ''}${text}`;
        streamingSnapshotRef.current[event.agentId] = `${streamingSnapshotRef.current[event.agentId] ?? ''}${text}`;
        scheduleStreamingFlush();
      }
      if (event.type === 'tool_use' || event.type === 'tool_result') {
        toolEventsBufferRef.current[event.agentId] = [...(toolEventsBufferRef.current[event.agentId] ?? []), event];
        toolEventsSnapshotRef.current[event.agentId] = [...(toolEventsSnapshotRef.current[event.agentId] ?? []), event];
        scheduleStreamingFlush();
      }
      if (event.type === 'agent_end') {
        setWaitingAgentIds((prev) => prev.filter((agentId) => agentId !== event.agentId));
        flushStreamingBuffers();
        if (pendingReplanAgentIdsRef.current.has(event.agentId)) {
          appendFinalizedStreamMessage(event.agentId);
          clearStreamState(event.agentId);
          return;
        }
        setTimeout(() => {
          fetchMessages({ silent: true }).catch(() => undefined);
          clearStreamState(event.agentId);
        }, 300);
      }
      if (event.type === 'error' || event.type === 'system') {
        setWaitingAgentIds((prev) => prev.filter((agentId) => agentId !== event.agentId));
        if (event.type === 'system') {
          setTimeout(() => {
            fetchMessages({ silent: true }).finally(() => clearStreamState(event.agentId));
          }, 300);
        }
      }
    },
    [
      appendFinalizedStreamMessage,
      clearStreamState,
      fetchMessages,
      flushStreamingBuffers,
      movePendingInterruptIntoMessages,
      scheduleStreamingFlush,
    ],
  );

  useSSE(roomId, handleEvent);

  const handleCreate = async (title: string, agentIds: string[]) => {
    const id = await createChatRoom(title, agentIds);
    await fetchRooms();
    navigate(`/console/chat/${id}`);
  };

  const handleUpdateAgents = async (id: string, agentIds: string[]) => {
    await updateRoomAgents(id, agentIds);
    await fetchRooms();
  };

  const handleSend = async (content: string, agentIds: string[]) => {
    if (!roomId) {
      return;
    }
    const targetAgentIds = agentIds.length ? agentIds : invitedAgents.map((agent) => agent.id);
    const localMessage: ChatMessageVO = {
      id: `local-user-${Date.now()}`,
      roomId,
      senderType: 'USER',
      senderId: 'me',
      senderName: '\u6211',
      content,
      createTime: new Date().toISOString(),
    };
    setPendingUserMessages((prev) => [...prev, localMessage]);
    setWaitingAgentIds(targetAgentIds);
    try {
      await sendMessage(roomId, content, agentIds);
    } catch (error) {
      setPendingUserMessages((prev) => prev.filter((message) => message.id !== localMessage.id));
      setWaitingAgentIds([]);
      throw error;
    }
  };

  const handleStopRunning = async () => {
    if (!roomId || runningAgentIds.length === 0) {
      return;
    }
    const agentIds = runningAgentIds;
    setWaitingAgentIds((prev) => prev.filter((agentId) => !agentIds.includes(agentId)));
    await Promise.all(agentIds.map((agentId) => interruptAgent(roomId, agentId, '')));
    await fetchMessages({ silent: true });
    agentIds.forEach(clearStreamState);
  };

  const handleClearMessages = async () => {
    if (!roomId || !confirm('\u786e\u5b9a\u6e05\u7a7a\u5f53\u524d\u804a\u5929\u5ba4\u7684\u804a\u5929\u8bb0\u5f55\u5417\uff1f')) {
      return;
    }
    await clearMessages(roomId);
    pendingReplanAgentIdsRef.current.clear();
    pendingInterruptMessagesRef.current = [];
    setMessages([]);
    setPendingUserMessages([]);
    setWaitingAgentIds([]);
    setStreaming({});
    setStreamingToolEvents({});
    setPendingInterruptMessages([]);
  };

  const handleDeleteRoom = async (id: string) => {
    if (!confirm('\u786e\u5b9a\u5220\u9664\u5f53\u524d\u804a\u5929\u5ba4\u53ca\u5176\u5168\u90e8\u6d88\u606f\u3001\u4f1a\u8bdd\u548c\u5de5\u4f5c\u76ee\u5f55\u5417\uff1f')) {
      return;
    }
    await deleteChatRoom(id);
    pendingReplanAgentIdsRef.current.clear();
    pendingInterruptMessagesRef.current = [];
    setMessages([]);
    setPendingUserMessages([]);
    setWaitingAgentIds([]);
    setStreaming({});
    setStreamingToolEvents({});
    setPendingInterruptMessages([]);
    await fetchRooms();
    if (roomId === id) {
      navigate('/console/chat');
    }
  };

  return (
    <div style={{ display: 'flex', gap: 16, height: 'calc(100vh - 64px)', minHeight: 0, overflow: 'hidden' }}>
      <RoomList
        rooms={rooms}
        currentRoomId={roomId}
        agents={agents}
        onCreate={handleCreate}
        onUpdateAgents={handleUpdateAgents}
        onDelete={handleDeleteRoom}
      />
      <ChatView
        room={currentRoom}
        agents={agents}
        messages={messages}
        streaming={streaming}
        streamingToolEvents={streamingToolEvents}
        pendingUserMessages={pendingUserMessages}
        waitingAgentIds={waitingAgentIds}
        runningAgentIds={runningAgentIds}
        pendingInterruptMessages={pendingInterruptMessages}
        onSend={handleSend}
        onClearMessages={handleClearMessages}
        onStopRunning={handleStopRunning}
      />
      <WorkspacePanel roomId={roomId} />
    </div>
  );
}
