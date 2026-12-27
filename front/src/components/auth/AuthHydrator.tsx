'use client';

import { useEffect } from 'react';
import { getCurrentUser } from '@/api/user';
import { useAuthStore } from '@/store/auth';

/**
 * Restores the Sa-Token session from `localStorage.satoken` after mount and
 * refreshes the current user profile. Rendered once in the root layout; it never
 * reads browser storage during SSR, so hydration stays deterministic.
 */
export function AuthHydrator({ children }: { children: React.ReactNode }) {
  useEffect(() => {
    let token: string | null = null;
    try {
      token = window.localStorage.getItem('satoken');
    } catch {
      token = null;
    }
    useAuthStore.getState().hydrate(token);
    if (token) {
      getCurrentUser()
        .then((user) => {
          if (useAuthStore.getState().token) {
            useAuthStore.getState().setUser(user);
          }
        })
        .catch(() => {
          // 401 is handled by the API client (clears token + redirects to /login).
        });
    }
  }, []);

  return <>{children}</>;
}
