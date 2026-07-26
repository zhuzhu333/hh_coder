import client from './client';

export interface AgentVO {
  id: string;
  name: string;
  description?: string;
  avatarUrl?: string;
  sysPrompt?: string;
  modelConfigId?: string;
  skillPath?: string;
  skillName?: string;
  skillIds?: string[];
  skillNames?: string[];
  mcpConfig?: string;
  mcpConfigIds?: string[];
  mcpServerCount: number;
  modelSource?: 'agent' | 'default';
  createTime?: string;
  updateTime?: string;
}

export interface SkillVO {
  name: string;
  description: string;
  path: string;
}

export interface AgentPayload {
  name: string;
  description?: string;
  avatarUrl?: string;
  sysPrompt?: string;
  modelConfigId?: string;
  skillPath?: string;
  mcpConfig?: string;
  skillIds?: string[];
  mcpConfigIds?: string[];
}

export async function listAgents() {
  const res = await client.get('/agents');
  return res.data.data as AgentVO[];
}

export async function createAgent(data: AgentPayload) {
  const res = await client.post('/agents', data);
  return res.data.data as string;
}

export async function updateAgent(id: string, data: AgentPayload) {
  await client.put(`/agents/${id}`, data);
}

export async function deleteAgent(id: string) {
  await client.delete(`/agents/${id}`);
}

export async function listSkills() {
  const res = await client.get('/skills');
  return res.data.data as SkillVO[];
}
