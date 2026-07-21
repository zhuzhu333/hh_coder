import client from './client';
import type { User } from '../store/auth';

export async function register(username: string, password: string, role?: string) {
  const res = await client.post('/auth/register', { username, password, role });
  return res.data.data as string;
}

export async function getCurrentUser() {
  const res = await client.get('/user/me');
  return res.data.data as User;
}
