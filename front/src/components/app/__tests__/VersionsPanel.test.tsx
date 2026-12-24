import { describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, within } from '@testing-library/react';
import type { AppVersionVO } from '@/api/app';
import { VersionsPanel } from '@/components/app/VersionsPanel';

function version(partial: Partial<AppVersionVO> & { id: string; versionNo: number }): AppVersionVO {
  return {
    summary: null,
    parentVersionId: null,
    runId: null,
    treeHash: 'hash',
    fileCount: 6,
    sizeBytes: 2048,
    active: false,
    createTime: '2026-12-25T01:00:00Z',
    ...partial,
  };
}

const V0 = version({ id: 'ver-0', versionNo: 0, summary: null, runId: null });
const V1 = version({ id: 'ver-1', versionNo: 1, summary: '完成 2048 小游戏', active: true, runId: 'run-1' });
const V2 = version({ id: 'ver-2', versionNo: 2, summary: '深色主题 + 撤销', runId: 'run-2' });

function renderPanel(props: Partial<React.ComponentProps<typeof VersionsPanel>> = {}) {
  const onActivate = vi.fn();
  const utils = render(
    <VersionsPanel versions={[V2, V0, V1]} activeRun={false} switchingVersionId={null} onActivate={onActivate} {...props} />,
  );
  return { ...utils, onActivate };
}

describe('VersionsPanel', () => {
  it('lists versions in ascending order, marks the active one, and disables its activate button', () => {
    renderPanel();
    const items = screen.getAllByTestId('version-item');
    expect(items.map((item) => item.getAttribute('data-version-no'))).toEqual(['0', '1', '2']);
    expect(screen.getByTestId('version-list')).toBeInTheDocument();

    const activeItem = items[1];
    expect(activeItem).toHaveAttribute('data-active', 'true');
    expect(activeItem).toHaveTextContent('当前版本');
    expect(within(activeItem).getByTestId('version-active-badge')).toBeInTheDocument();
    expect(within(activeItem).getByTestId('version-activate-button')).toBeDisabled();

    // other versions keep their markers and enabled switch buttons
    expect(items[0]).toHaveAttribute('data-active', 'false');
    expect(items[2]).toHaveAttribute('data-active', 'false');
    expect(within(items[0]).getByTestId('version-activate-button')).toBeEnabled();
    expect(within(items[2]).getByTestId('version-activate-button')).toBeEnabled();
    expect(within(items[2]).getByTestId('version-activate-button')).toHaveTextContent('切换');
  });

  it('calls onActivate with the selected non-active version', () => {
    const { onActivate } = renderPanel();
    const items = screen.getAllByTestId('version-item');
    const switchButton = within(items[2]).getByTestId('version-activate-button');
    expect(switchButton).toHaveAttribute('data-version-no', '2');
    fireEvent.click(switchButton);
    expect(onActivate).toHaveBeenCalledTimes(1);
    expect(onActivate).toHaveBeenCalledWith(expect.objectContaining({ id: 'ver-2', versionNo: 2 }));
  });

  it('disables every switch button and shows a lock hint while a run is active', () => {
    const { onActivate } = renderPanel({ activeRun: true });
    const buttons = screen.getAllByTestId('version-activate-button');
    expect(buttons).toHaveLength(3);
    buttons.forEach((button) => expect(button).toBeDisabled());
    expect(screen.getByTestId('version-lock-hint')).toHaveTextContent('版本切换暂时锁定');
    // active marker stays visible even when switching is locked
    const items = screen.getAllByTestId('version-item');
    expect(within(items[1]).getByTestId('version-active-badge')).toBeInTheDocument();
    fireEvent.click(buttons[2]);
    expect(onActivate).not.toHaveBeenCalled();
  });

  it('shows a switching state and disables all buttons while a version switch is in flight', () => {
    renderPanel({ switchingVersionId: 'ver-0' });
    const items = screen.getAllByTestId('version-item');
    const switchingButton = within(items[0]).getByTestId('version-activate-button');
    expect(switchingButton).toHaveTextContent('切换中');
    expect(switchingButton).toBeDisabled();
    items.forEach((item) => {
      expect(within(item).getByTestId('version-activate-button')).toBeDisabled();
    });
    expect(items[0]).toHaveClass('is-switching');
    // active version marker remains
    expect(within(items[1]).getByTestId('version-active-badge')).toBeInTheDocument();
  });

  it('shows an empty state when no versions exist', () => {
    renderPanel({ versions: [] });
    expect(screen.queryByTestId('version-list')).not.toBeInTheDocument();
    expect(screen.getByText('还没有版本记录。')).toBeInTheDocument();
  });
});
