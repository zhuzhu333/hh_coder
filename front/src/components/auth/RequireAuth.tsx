'use client';

import { useEffect } from 'react';
import { useRouter } from 'next/navigation';
import { useAuthStore } from '@/store/auth';
import { AuthLoading } from './AuthLoading';

/**
 * Client-side route guard for `/console/**`. Waits for the auth store to
 * hydrate from `localStorage.satoken`; unauthenticated visitors are redirected
 * to `/login` before any protected content (or data request) is rendered.
 */
export function RequireAuth({ children }: { children: React.ReactNode }) {
  const hydrated = useAuthStore((state) => state.hydrated);
  const token = useAuthStore((state) => state.token);
  const router = useRouter();

  useEffect(() => {
    if (hydrated && !token) {
      router.replace('/login');
    }
  }, [hydrated, token, router]);

  if (!hydrated) {
    return <AuthLoading label="正在恢复登录状态…" />;
  }
  if (!token) {
    return <AuthLoading label="正在前往登录…" />;
  }
  return <>{children}</>;
}
