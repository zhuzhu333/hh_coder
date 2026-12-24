'use client';

import { useEffect } from 'react';
import { useRouter } from 'next/navigation';
import { useAuthStore } from '@/store/auth';
import { AuthLoading } from './AuthLoading';

/**
 * Guard for `/login` and `/register`: an already authenticated visitor is sent
 * straight to the App Studio home (`/console/apps`). The children (the form)
 * are still rendered on the server and on the first client render, so there is
 * no hydration mismatch and the form appears without an extra flash.
 */
export function GuestOnly({ children }: { children: React.ReactNode }) {
  const hydrated = useAuthStore((state) => state.hydrated);
  const token = useAuthStore((state) => state.token);
  const router = useRouter();

  useEffect(() => {
    if (hydrated && token) {
      router.replace('/console/apps');
    }
  }, [hydrated, token, router]);

  if (hydrated && token) {
    return <AuthLoading label="正在进入应用工坊…" />;
  }
  return <>{children}</>;
}
