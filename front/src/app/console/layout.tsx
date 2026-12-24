import { RequireAuth } from '@/components/auth/RequireAuth';
import { ConsoleShell } from '@/components/layout/ConsoleShell';

/**
 * Protected console layout: client-side auth guard plus the shared Atoms-style
 * light top navigation. All data is fetched from client components after the
 * guard passes; nothing protected is rendered on the server without a token.
 */
export default function ConsoleLayout({ children }: { children: React.ReactNode }) {
  return (
    <RequireAuth>
      <ConsoleShell>{children}</ConsoleShell>
    </RequireAuth>
  );
}
