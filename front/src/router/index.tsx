import { createBrowserRouter, Navigate } from 'react-router-dom';
import type { ReactNode } from 'react';
import ChatPage from '../pages/chat';
import ConsoleLayout from '../pages/console';
import EmployeesPage from '../pages/employees';
import LoginPage from '../pages/login';
import ModelsPage from '../pages/models';
import RegisterPage from '../pages/register';
import { useAuthStore } from '../store/auth';

function RequireAuth({ children }: { children: ReactNode }) {
  const isLoggedIn = useAuthStore((state) => state.isLoggedIn());
  if (!isLoggedIn) {
    return <Navigate to="/login" replace />;
  }
  return <>{children}</>;
}

function GuestOnly({ children }: { children: ReactNode }) {
  const isLoggedIn = useAuthStore((state) => state.isLoggedIn());
  if (isLoggedIn) {
    return <Navigate to="/console/models" replace />;
  }
  return <>{children}</>;
}

export const router = createBrowserRouter([
  {
    path: '/login',
    element: (
      <GuestOnly>
        <LoginPage />
      </GuestOnly>
    ),
  },
  {
    path: '/register',
    element: (
      <GuestOnly>
        <RegisterPage />
      </GuestOnly>
    ),
  },
  {
    path: '/console',
    element: (
      <RequireAuth>
        <ConsoleLayout />
      </RequireAuth>
    ),
    children: [
      { index: true, element: <Navigate to="/console/models" replace /> },
      { path: 'models', element: <ModelsPage /> },
      { path: 'employees', element: <EmployeesPage /> },
      { path: 'chat', element: <ChatPage /> },
    ],
  },
  {
    path: '*',
    element: <Navigate to="/login" replace />,
  },
]);
