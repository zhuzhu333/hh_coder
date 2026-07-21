import client from './client';

export interface ModelConfigVO {
  id: string;
  name: string;
  provider: string;
  endpointUrl: string;
  modelName: string;
  createTime: string;
  updateTime: string;
}

export interface ModelConfigPayload {
  name: string;
  provider: string;
  apiKey?: string;
  endpointUrl: string;
  modelName: string;
}

export async function listModelConfigs() {
  const res = await client.get('/model-configs');
  return res.data.data as ModelConfigVO[];
}

export async function createModelConfig(data: ModelConfigPayload) {
  const res = await client.post('/model-configs', data);
  return res.data.data as string;
}

export async function updateModelConfig(id: string, data: Partial<ModelConfigPayload>) {
  await client.put(`/model-configs/${id}`, data);
}

export async function deleteModelConfig(id: string) {
  await client.delete(`/model-configs/${id}`);
}

export async function testConnectivity(endpointUrl: string, apiKey: string) {
  const res = await client.post('/model-configs/test', { endpointUrl, apiKey });
  return res.data.data as string[];
}
