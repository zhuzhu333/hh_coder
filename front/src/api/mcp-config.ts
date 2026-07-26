import client from './client';

export interface McpConfigVO {
  id: string;
  name: string;
  description?: string;
  sourceType: 'json' | 'folder';
  sourcePath?: string;
  configJson?: string;
  serverCount: number;
  enabled: boolean;
  createTime?: string;
  updateTime?: string;
}

export interface McpConfigPayload {
  name: string;
  description?: string;
  configJson: string;
}

export interface McpConfigImportPayload {
  name: string;
  description?: string;
  path: string;
}

export interface McpConfigValidation {
  valid: boolean;
  serverCount: number;
  message?: string;
}

export async function listMcpConfigs() {
  const res = await client.get('/mcp-configs');
  return res.data.data as McpConfigVO[];
}

export async function createMcpConfig(data: McpConfigPayload) {
  const res = await client.post('/mcp-configs', data);
  return res.data.data as string;
}

export async function updateMcpConfig(id: string, data: Partial<McpConfigPayload>) {
  await client.put(`/mcp-configs/${id}`, data);
}

export async function deleteMcpConfig(id: string) {
  await client.delete(`/mcp-configs/${id}`);
}

export async function importMcpConfig(data: McpConfigImportPayload) {
  const res = await client.post('/mcp-configs/import', data);
  return res.data.data as string;
}

export async function validateMcpConfig(configJson: string) {
  const res = await client.post('/mcp-configs/validate', { configJson });
  return res.data.data as McpConfigValidation;
}
