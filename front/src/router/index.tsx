import { createBrowserRouter, Navigate } from 'react-router-dom';
import ChatPage from '../pages/chat';
import ConsoleLayout from '../pages/console';
import EmployeesPage from '../pages/employees';
import LoginPage from '../pages/login';
import McpConfigsPage from '../pages/mcp-configs';
import ModelsPage from '../pages/models';
import RegisterPage from '../pages/register';
import SkillPackagesPage from '../pages/skills';
import { GuestOnly, RequireAuth } from './guards';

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
      { path: 'mcp-configs', element: <McpConfigsPage /> },
      { path: 'skills', element: <SkillPackagesPage /> },
      { path: 'employees', element: <EmployeesPage /> },
      { path: 'chat', element: <ChatPage /> },
      { path: 'chat/:roomId', element: <ChatPage /> },
    ],
  },
  {
    path: '*',
    element: <Navigate to="/login" replace />,
  },
]);
