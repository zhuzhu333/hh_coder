'use client';

import { Check, GitBranch, Loader2, RefreshCw } from 'lucide-react';
import type { AppVersionVO } from '@/api/app';
import { formatBytes, formatDateTime } from '@/lib/format';

interface VersionsPanelProps {
  versions: AppVersionVO[];
  loading?: boolean;
  /** True while a run is active (or being cancelled) — switching is locked. */
  activeRun: boolean;
  switchingVersionId: string | null;
  error?: string | null;
  onActivate: (version: AppVersionVO) => void;
  onRefresh?: () => void;
}

/**
 * Version history list: active marker, activate button per version, disabled
 * while switching or while a run is active (with an inline explanation).
 */
export function VersionsPanel({
  versions,
  loading = false,
  activeRun,
  switchingVersionId,
  error = null,
  onActivate,
  onRefresh,
}: VersionsPanelProps) {
  const switching = switchingVersionId !== null;
  const sorted = [...versions].sort((a, b) => a.versionNo - b.versionNo);

  return (
    <div className="panel-body">
      <div className="panel-body-head">
        <div>
          <h3 className="panel-subtitle">版本历史</h3>
          <p className="panel-desc">每次成功的构建会生成一个不可变版本，可随时切换回旧版本预览。</p>
        </div>
        {onRefresh ? (
          <button type="button" className="icon-btn" onClick={onRefresh} aria-label="刷新版本列表" title="刷新版本列表">
            <RefreshCw size={15} aria-hidden="true" />
          </button>
        ) : null}
      </div>

      {activeRun ? (
        <div className="panel-hint panel-hint-warn" data-testid="version-lock-hint" role="status">
          <span className="dot dot-active pulse" aria-hidden="true" />
          应用正在运行，版本切换暂时锁定；请等待运行结束或先停止运行。
        </div>
      ) : null}

      {error ? (
        <div className="banner banner-error" role="alert">
          <span className="banner-text">{error}</span>
        </div>
      ) : null}

      {loading && sorted.length === 0 ? (
        <div className="panel-empty">
          <Loader2 size={16} className="spin" aria-hidden="true" />
          正在加载版本…
        </div>
      ) : sorted.length === 0 ? (
        <div className="panel-empty">还没有版本记录。</div>
      ) : (
        <div className="version-list" data-testid="version-list" role="list">
          {sorted.map((version) => {
            const isActive = version.active;
            const isSwitchingThis = switchingVersionId === version.id;
            const disabled = isActive || switching || activeRun;
            const buttonLabel = isSwitchingThis ? '切换中…' : isActive ? '当前版本' : '切换';
            const buttonTitle = isActive
              ? '这是当前激活版本'
              : activeRun
                ? '应用正在运行，暂不能切换版本'
                : switching
                  ? '正在切换版本，请稍候'
                  : `切换到 v${version.versionNo}`;
            return (
              <div
                key={version.id}
                className={`version-item${isActive ? ' is-active' : ''}${isSwitchingThis ? ' is-switching' : ''}`}
                data-testid="version-item"
                data-version-no={version.versionNo}
                data-version-id={version.id}
                data-active={isActive ? 'true' : 'false'}
                role="listitem"
              >
                <div className="version-main">
                  <div className="version-head">
                    <span className="version-no">v{version.versionNo}</span>
                    {isActive ? (
                      <span className="badge badge-success version-active-badge" data-testid="version-active-badge">
                        <Check size={12} aria-hidden="true" />
                        当前版本
                      </span>
                    ) : null}
                    {isSwitchingThis ? (
                      <span className="badge badge-active">
                        <Loader2 size={12} className="spin" aria-hidden="true" />
                        切换中
                      </span>
                    ) : null}
                  </div>
                  <p className="version-summary">{version.summary || (version.versionNo === 0 ? '初始模板版本' : '构建版本')}</p>
                  <p className="version-meta">
                    {formatDateTime(version.createTime)} · {version.fileCount} 个文件 · {formatBytes(version.sizeBytes)}
                    {version.runId ? ` · 运行 ${version.runId.slice(0, 8)}` : ''}
                  </p>
                </div>
                <button
                  type="button"
                  className={`btn btn-secondary btn-sm version-activate-btn${isActive ? ' is-active' : ''}`}
                  data-testid="version-activate-button"
                  data-version-no={version.versionNo}
                  data-version-id={version.id}
                  onClick={() => onActivate(version)}
                  disabled={disabled}
                  title={buttonTitle}
                  aria-label={`切换版本 v${version.versionNo}${isActive ? '（当前版本）' : ''}`}
                >
                  {isSwitchingThis ? (
                    <Loader2 size={13} className="spin" aria-hidden="true" />
                  ) : isActive ? (
                    <Check size={13} aria-hidden="true" />
                  ) : (
                    <GitBranch size={13} aria-hidden="true" />
                  )}
                  {buttonLabel}
                </button>
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}
