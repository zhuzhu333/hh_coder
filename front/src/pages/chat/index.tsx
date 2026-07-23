import { useCallback, useEffect, useMemo, useState } from 'react';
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

  const currentRoom = useMemo(() => rooms.find((room) => room.id === roomId), [roomId, rooms]);

  const fetchRooms = async () => {
    const [roomList, agentList] = await Promise.all([listChatRooms(), listAgents()]);
    setRooms(roomList);
    setAgents(agentList);
  };

  const fetchMessages = useCallback(async () => {
    if (!roomId) {
      setMessages([]);
      return;
    }
    setMessages(await listMessages(roomId));
  }, [roomId]);

  useEffect(() => {
    fetchRooms();
  }, []);

  useEffect(() => {
    fetchMessages();
  }, [fetchMessages]);

  const handleEvent = useCallback(
    (event: GraphNodeResponse) => {
      if (event.type === 'text_delta') {
        const text = typeof event.payload.text === 'string' ? event.payload.text : '';
        setStreaming((prev) => ({ ...prev, [event.agentId]: `${prev[event.agentId] ?? ''}${text}` }));
      }
      if (event.type === 'agent_end') {
        setTimeout(() => {
          fetchMessages();
          setStreaming((prev) => {
            const next = { ...prev };
            delete next[event.agentId];
            return next;
          });
        }, 300);
      }
    },
    [fetchMessages],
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
    await sendMessage(roomId, content, agentIds);
    await fetchMessages();
  };

  const handleInterrupt = async (agentId: string, message: string) => {
    if (!roomId) {
      return;
    }
    await interruptAgent(roomId, agentId, message);
  };

  const handleClearMessages = async () => {
    if (!roomId || !confirm('确定清空当前聊天室的聊天记录？')) {
      return;
    }
    await clearMessages(roomId);
    setMessages([]);
    setStreaming({});
  };

  const handleDeleteRoom = async (id: string) => {
    if (!confirm('确定删除当前聊天室及其全部消息、会话和工作目录吗？')) {
      return;
    }
    await deleteChatRoom(id);
    setMessages([]);
    setStreaming({});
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
        onSend={handleSend}
        onClearMessages={handleClearMessages}
        onInterrupt={handleInterrupt}
      />
      <WorkspacePanel roomId={roomId} />
    </div>
  );
}
