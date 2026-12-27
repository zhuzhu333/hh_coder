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
  /** True once the token has been read from localStorage on the client. */
  hydrated: boolean;
  hydrate: (token: string | null) => void;
  setUser: (user: User | null) => void;
  setAuth: (user: User, token: string) => void;
  clearAuth: () => void;
  isLoggedIn: () => boolean;
}

function persistToken(token: string | null) {
  if (typeof window === 'undefined') {
    return;
  }
  try {
    if (token) {
      window.localStorage.setItem('satoken', token);
    } else {
      window.localStorage.removeItem('satoken');
    }
  } catch {
    // Storage can be unavailable (private mode); the in-memory token still works.
  }
}

/**
 * Auth state for the client-only Sa-Token flow (`localStorage.satoken` +
 * `satoken` request header). Nothing here touches `localStorage` at module
 * evaluation time, so importing the store during SSR is safe; `AuthHydrator`
 * reads the token after mount.
 */
export const useAuthStore = create<AuthState>((set, get) => ({
  user: null,
  token: null,
  hydrated: false,
  hydrate: (token) => set({ token: token || null, hydrated: true, ...(token ? {} : { user: null }) }),
  setUser: (user) => set({ user }),
  setAuth: (user, token) => {
    persistToken(token);
    set({ user, token, hydrated: true });
  },
  clearAuth: () => {
    persistToken(null);
    set({ user: null, token: null, hydrated: true });
  },
  isLoggedIn: () => Boolean(get().token),
}));
