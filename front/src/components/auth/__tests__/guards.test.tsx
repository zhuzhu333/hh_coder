import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import { AuthHydrator } from '@/components/auth/AuthHydrator';
import { GuestOnly } from '@/components/auth/GuestOnly';
import { RequireAuth } from '@/components/auth/RequireAuth';
import { routerMock } from '@/test/mocks/next-navigation';
import { useAuthStore } from '@/store/auth';
import { getCurrentUser } from '@/api/user';

vi.mock('@/api/user', () => ({
  getCurrentUser: vi.fn(),
  register: vi.fn(),
}));

const mockedGetCurrentUser = vi.mocked(getCurrentUser);

const USER = { userId: 'u-1', username: 'admin', role: 'admin', avatar: '' };

function resetStore() {
  useAuthStore.setState({ user: null, token: null, hydrated: false });
}

describe('RequireAuth', () => {
  beforeEach(() => {
    resetStore();
    mockedGetCurrentUser.mockReset();
    window.localStorage.clear();
  });

  it('redirects unauthenticated visitors to /login and never renders protected content', async () => {
    render(
      <RequireAuth>
        <div data-testid="protected-content">机密内容</div>
      </RequireAuth>,
    );

    // before hydration: neutral loading state, no redirect yet
    expect(screen.getByTestId('auth-loading')).toBeInTheDocument();
    expect(screen.queryByTestId('protected-content')).not.toBeInTheDocument();
    expect(routerMock.replace).not.toHaveBeenCalled();

    act(() => {
      useAuthStore.getState().hydrate(null);
    });

    await waitFor(() => expect(routerMock.replace).toHaveBeenCalledWith('/login'));
    expect(screen.queryByTestId('protected-content')).not.toBeInTheDocument();
    expect(screen.getByTestId('auth-loading')).toBeInTheDocument();
  });

  it('restores the session from localStorage.satoken after refresh and renders the protected page', async () => {
    window.localStorage.setItem('satoken', 'token-abc');
    mockedGetCurrentUser.mockResolvedValue(USER);

    render(
      <AuthHydrator>
        <RequireAuth>
          <div data-testid="protected-content">应用工坊</div>
        </RequireAuth>
      </AuthHydrator>,
    );

    expect(await screen.findByTestId('protected-content')).toBeInTheDocument();
    expect(routerMock.replace).not.toHaveBeenCalled();
    expect(mockedGetCurrentUser).toHaveBeenCalledTimes(1);
    await waitFor(() => expect(useAuthStore.getState().user?.username).toBe('admin'));
    expect(useAuthStore.getState().token).toBe('token-abc');
    expect(useAuthStore.getState().hydrated).toBe(true);
  });

  it('redirects without fetching the profile when no token is persisted', async () => {
    render(
      <AuthHydrator>
        <RequireAuth>
          <div data-testid="protected-content">应用工坊</div>
        </RequireAuth>
      </AuthHydrator>,
    );

    await waitFor(() => expect(routerMock.replace).toHaveBeenCalledWith('/login'));
    expect(mockedGetCurrentUser).not.toHaveBeenCalled();
    expect(screen.queryByTestId('protected-content')).not.toBeInTheDocument();
  });

  it('redirects when the stored token is cleared (logout / 401)', async () => {
    window.localStorage.setItem('satoken', 'token-abc');
    mockedGetCurrentUser.mockResolvedValue(USER);

    render(
      <AuthHydrator>
        <RequireAuth>
          <div data-testid="protected-content">应用工坊</div>
        </RequireAuth>
      </AuthHydrator>,
    );
    expect(await screen.findByTestId('protected-content')).toBeInTheDocument();

    act(() => {
      useAuthStore.getState().clearAuth();
    });

    await waitFor(() => expect(routerMock.replace).toHaveBeenCalledWith('/login'));
    expect(window.localStorage.getItem('satoken')).toBeNull();
    expect(screen.queryByTestId('protected-content')).not.toBeInTheDocument();
  });
});

describe('GuestOnly', () => {
  beforeEach(() => {
    resetStore();
    mockedGetCurrentUser.mockReset();
    window.localStorage.clear();
  });

  it('renders the login form for logged-out visitors', async () => {
    render(
      <GuestOnly>
        <div data-testid="login-form">登录表单</div>
      </GuestOnly>,
    );
    expect(screen.getByTestId('login-form')).toBeInTheDocument();

    act(() => {
      useAuthStore.getState().hydrate(null);
    });
    expect(screen.getByTestId('login-form')).toBeInTheDocument();
    expect(routerMock.replace).not.toHaveBeenCalled();
  });

  it('redirects an already authenticated visitor to /console/apps', async () => {
    window.localStorage.setItem('satoken', 'token-abc');
    mockedGetCurrentUser.mockResolvedValue(USER);

    render(
      <AuthHydrator>
        <GuestOnly>
          <div data-testid="login-form">登录表单</div>
        </GuestOnly>
      </AuthHydrator>,
    );

    await waitFor(() => expect(routerMock.replace).toHaveBeenCalledWith('/console/apps'));
    expect(screen.queryByTestId('login-form')).not.toBeInTheDocument();
    expect(screen.getByTestId('auth-loading')).toBeInTheDocument();
  });

  it('redirects to /console/apps right after a successful login sets the auth state', async () => {
    render(
      <GuestOnly>
        <div data-testid="login-form">登录表单</div>
      </GuestOnly>,
    );

    act(() => {
      useAuthStore.getState().setAuth(USER, 'fresh-token');
    });

    await waitFor(() => expect(routerMock.replace).toHaveBeenCalledWith('/console/apps'));
    expect(window.localStorage.getItem('satoken')).toBe('fresh-token');
    expect(screen.queryByTestId('login-form')).not.toBeInTheDocument();
  });
});

describe('auth store persistence', () => {
  beforeEach(() => {
    resetStore();
    window.localStorage.clear();
  });

  it('persists the token in localStorage.satoken and clears it on logout', () => {
    useAuthStore.getState().setAuth(USER, 'tok-1');
    expect(window.localStorage.getItem('satoken')).toBe('tok-1');
    expect(useAuthStore.getState().isLoggedIn()).toBe(true);

    useAuthStore.getState().clearAuth();
    expect(window.localStorage.getItem('satoken')).toBeNull();
    expect(useAuthStore.getState().isLoggedIn()).toBe(false);
    expect(useAuthStore.getState().user).toBeNull();
  });

  it('starts unhydrated so importing the store on the server never touches localStorage', () => {
    expect(useAuthStore.getState().hydrated).toBe(false);
    expect(useAuthStore.getState().token).toBeNull();
  });
});
