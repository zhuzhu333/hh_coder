/**
 * 预览 iframe 在版本切换 / 文件改写 / HMR / 前端刷新预览时可能瞬时 detach 或 reload；
 * 读取 iframe 内 DOM 的操作在遇到这类瞬时错误时短暂重试，避免把正常重载当成失败。
 */
const TRANSIENT_FRAME_ERROR =
  /Frame was detached|frame was detached|Execution context was destroyed|Cannot find context|Navigating frame was detached|Target navigated/i;

export function isTransientFrameError(error: unknown): boolean {
  const message = String((error as Error)?.message ?? error ?? '');
  return TRANSIENT_FRAME_ERROR.test(message);
}

export async function withFrameRetry<T>(action: () => Promise<T>, attempts = 15, delayMs = 250): Promise<T> {
  let lastError: unknown;
  for (let index = 0; index < attempts; index += 1) {
    try {
      return await action();
    } catch (error) {
      lastError = error;
      if (!isTransientFrameError(error)) {
        throw error;
      }
      await new Promise((resolve) => setTimeout(resolve, delayMs));
    }
  }
  throw lastError;
}
