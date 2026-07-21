import client from './client';

export interface LoginResponse {
  userId: string;
  username?: string;
  role: string;
  token: string;
  avatar: string;
}

export async function login(username: string, password: string) {
  const res = await client.post('/auth/login', { username, password });
  return res.data.data as LoginResponse;
}

export async function logout() {
  await client.post('/auth/logout');
}
