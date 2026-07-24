import client, { SILENT_ERROR_HEADER } from './client';

export interface ChatRoomVO {
  id: string;
  title: string;
  agentIds: string[];
  createTime?: string;
  updateTime?: string;
}

export interface ChatMessageVO {
  id: string;
  roomId: string;
  senderType: 'USER' | 'AGENT' | 'SYSTEM';
  senderId: string;
  senderName?: string;
  senderAvatar?: string;
  content?: string;
  toolEvents?: string;
  createTime?: string;
}

export async function listChatRooms() {
  const res = await client.get('/chat-rooms');
  return res.data.data as ChatRoomVO[];
}

export async function createChatRoom(title: string, agentIds: string[]) {
  const res = await client.post('/chat-rooms', { title, agentIds });
  return res.data.data as string;
}

export async function updateRoomAgents(roomId: string, agentIds: string[]) {
  await client.put(`/chat-rooms/${roomId}/agents`, { agentIds });
}

export async function warmupChatRoom(roomId: string) {
  await client.post(`/chat-rooms/${roomId}/warmup`, undefined, {
    headers: { [SILENT_ERROR_HEADER]: '1' },
  });
}

export async function listMessages(roomId: string, options?: { silent?: boolean }) {
  const res = await client.get(`/chat-rooms/${roomId}/messages`, {
    timeout: 30000,
    headers: options?.silent ? { [SILENT_ERROR_HEADER]: '1' } : undefined,
  });
  return res.data.data as ChatMessageVO[];
}

export async function sendMessage(roomId: string, content: string, agentIds: string[]) {
  const res = await client.post(`/chat-rooms/${roomId}/messages`, { content, agentIds });
  return res.data.data as string;
}

export async function clearMessages(roomId: string) {
  await client.delete(`/chat-rooms/${roomId}/messages`);
}

export async function deleteChatRoom(roomId: string) {
  await client.delete(`/chat-rooms/${roomId}`);
}

export async function interruptAgent(roomId: string, agentId: string, message: string) {
  await client.post(`/chat-rooms/${roomId}/interrupt`, { agentId, message });
}
