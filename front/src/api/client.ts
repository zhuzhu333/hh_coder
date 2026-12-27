import axios, { type AxiosError } from 'axios';
import { useAuthStore } from '@/store/auth';

/**
 * Error thrown for every failed API call (HTTP failure or a `Result.code != 0`
 * business failure). Pages render `error.message` inline instead of using
 * `alert()`.
 */
export class ApiError extends Error {
  readonly code: string;
  readonly status?: number;

  constructor(message: string, code = 'UNKNOWN', status?: number) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
  }
}

export const API_TIMEOUT_MS = 30_000;
/** Long-running endpoints (container ensure / version switch / app creation). */
export const LONG_TIMEOUT_MS = 180_000;
/**
 * Template / experience app creation (`POST /apps` with `templateId`): the
 * backend may run a full synchronous `ensurePreview` (docker run + npm ci +
 * health check, ~360-390s worst case), so creation gets a longer budget than
 * the other long-running endpoints.
 */
export const CREATE_APP_TIMEOUT_MS = 480_000;

const client = axios.create({
  baseURL: '/api/hh',
  timeout: API_TIMEOUT_MS,
  headers: { 'Content-Type': 'application/json' },
});

function readToken(): string | null {
  if (typeof window === 'undefined') {
    return null;
  }
  try {
    return window.localStorage.getItem('satoken');
  } catch {
    return null;
  }
}

function handleUnauthorized() {
  useAuthStore.getState().clearAuth();
  if (typeof window === 'undefined') {
    return;
  }
  const path = window.location.pathname;
  if (path === '/login' || path === '/register') {
    return;
  }
  // Full navigation guarantees every in-memory store/effect is reset.
  window.location.replace('/login');
}

client.interceptors.request.use((config) => {
  const token = readToken();
  if (token) {
    config.headers.set('satoken', token);
  }
  return config;
});

client.interceptors.response.use(
  (response) => {
    const body = response.data as { code?: string | number; message?: string } | null;
    if (body && typeof body === 'object' && body.code !== undefined && body.code !== null) {
      if (String(body.code) !== '0') {
        return Promise.reject(
          new ApiError(body.message || '请求失败，请稍后重试', String(body.code), response.status),
        );
      }
    }
    return response;
  },
  (error: AxiosError<{ code?: string; message?: string }>) => {
    const status = error.response?.status;
    if (status === 401) {
      handleUnauthorized();
      return Promise.reject(
        new ApiError(error.response?.data?.message || '登录已失效，请重新登录', 'UNAUTHORIZED', 401),
      );
    }
    const body = error.response?.data;
    let message = body?.message;
    if (!message) {
      if (error.code === 'ECONNABORTED') {
        message = '请求超时，请稍后重试';
      } else if (status && status >= 500) {
        message = '服务暂时不可用，请稍后重试';
      } else {
        message = '网络连接失败，请确认后端服务已启动';
      }
    }
    return Promise.reject(new ApiError(message, body?.code || (status ? `HTTP_${status}` : 'NETWORK_ERROR'), status));
  },
);

/** Extract a user-displayable message from any thrown value. */
export function apiErrorMessage(error: unknown, fallback = '操作失败，请稍后重试'): string {
  if (error instanceof ApiError) {
    return error.message || fallback;
  }
  if (error instanceof Error && error.message) {
    return error.message;
  }
  return fallback;
}

/** Extract the business/HTTP error code (`A020003`, `A020001`, ...) when present. */
export function apiErrorCode(error: unknown): string | null {
  return error instanceof ApiError ? error.code : null;
}

export default client;
