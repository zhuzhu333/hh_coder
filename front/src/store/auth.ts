import { create } from 'zustand';

export interface User {
  userId: string;
  username: string;
  role: string;
  avatar: string;
}

interface AuthState {
  user: User | null;
  token: string | null;
  setAuth: (user: User, token: string) => void;
  clearAuth: () => void;
  isLoggedIn: () => boolean;
}

export const useAuthStore = create<AuthState>((set, get) => ({
  user: null,
  token: localStorage.getItem('satoken'),
  setAuth: (user, token) => {
    localStorage.setItem('satoken', token);
    set({ user, token });
  },
  clearAuth: () => {
    localStorage.removeItem('satoken');
    set({ user: null, token: null });
  },
  isLoggedIn: () => Boolean(get().token),
}));
