import client from './client';

export interface SkillPackageVO {
  id: string;
  name: string;
  description?: string;
  packagePath: string;
  entryFile?: string;
  hasScripts: boolean;
  hasReferences: boolean;
  hasMcp: boolean;
  mcpServerCount: number;
  enabled: boolean;
  createTime?: string;
  updateTime?: string;
}

export async function listSkillPackages() {
  const res = await client.get('/skill-packages');
  return res.data.data as SkillPackageVO[];
}

export async function importSkillPackage(path: string) {
  const res = await client.post('/skill-packages/import', { path });
  return res.data.data as string;
}

export async function refreshSkillPackage(id: string) {
  await client.post(`/skill-packages/${id}/refresh`);
}

export async function deleteSkillPackage(id: string) {
  await client.delete(`/skill-packages/${id}`);
}
