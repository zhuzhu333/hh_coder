import client from './client';

export interface WorkspaceFileVO {
  name: string;
  path: string;
  directory: boolean;
  size: number;
  note?: string;
  children: WorkspaceFileVO[];
}

export async function listWorkspaceFiles(roomId: string) {
  const res = await client.get(`/workspace/${roomId}/files`);
  return res.data.data as WorkspaceFileVO[];
}

export async function readWorkspaceFile(roomId: string, path: string) {
  const query = new URLSearchParams({ path }).toString();
  const res = await client.get(`/workspace/${roomId}/file?${query}`);
  return res.data.data as string;
}

export function downloadWorkspaceFileUrl(roomId: string, path: string) {
  const query = new URLSearchParams({ path }).toString();
  return `/api/hh/workspace/${roomId}/download?${query}`;
}

export async function saveFileNote(roomId: string, path: string, note: string) {
  await client.post(`/workspace/${roomId}/notes`, { path, note });
}
