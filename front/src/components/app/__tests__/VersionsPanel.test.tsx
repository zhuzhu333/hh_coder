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
  const onDelete = vi.fn();
  const utils = render(
    <VersionsPanel
      versions={[V2, V0, V1]}
      activeRun={false}
      switchingVersionId={null}
      onActivate={onActivate}
      onDelete={onDelete}
      {...props}
    />,
  );
  return { ...utils, onActivate, onDelete };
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

  it('renders a delete button per version with the documented data attributes and disables the active one', () => {
    renderPanel();
    // description explains deletion + automatic renumbering
    expect(screen.getByText(/非当前激活版本可以删除/)).toBeInTheDocument();
    expect(screen.getByText(/自动重新编号/)).toBeInTheDocument();

    const items = screen.getAllByTestId('version-item');
    const expected = [
      { id: 'ver-0', no: '0' },
      { id: 'ver-1', no: '1' },
      { id: 'ver-2', no: '2' },
    ];
    items.forEach((item, index) => {
      const deleteButton = within(item).getByTestId('version-delete-button');
      expect(deleteButton).toHaveAttribute('data-version-no', expected[index].no);
      expect(deleteButton).toHaveAttribute('data-version-id', expected[index].id);
      expect(deleteButton).toHaveAttribute('aria-label', `删除版本 v${expected[index].no}`);
    });

    // active version cannot be deleted and explains why
    const activeDelete = within(items[1]).getByTestId('version-delete-button');
    expect(activeDelete).toBeDisabled();
    expect(activeDelete).toHaveAttribute('title', '当前激活版本不可删除，请先切换到其他版本');
    // non-active versions can be deleted
    expect(within(items[0]).getByTestId('version-delete-button')).toBeEnabled();
    expect(within(items[0]).getByTestId('version-delete-button')).toHaveAttribute('title', '删除版本 v0');
    expect(within(items[2]).getByTestId('version-delete-button')).toBeEnabled();
    expect(within(items[2]).getByTestId('version-delete-button')).toHaveAttribute('title', '删除版本 v2');
  });

  it('calls onDelete with the selected non-active version only', () => {
    const { onDelete, onActivate } = renderPanel();
    const items = screen.getAllByTestId('version-item');

    // disabled active delete button is a no-op
    fireEvent.click(within(items[1]).getByTestId('version-delete-button'));
    expect(onDelete).not.toHaveBeenCalled();

    fireEvent.click(within(items[2]).getByTestId('version-delete-button'));
    expect(onDelete).toHaveBeenCalledTimes(1);
    expect(onDelete).toHaveBeenCalledWith(expect.objectContaining({ id: 'ver-2', versionNo: 2 }));
    // deleting never triggers activation
    expect(onActivate).not.toHaveBeenCalled();
  });

  it('disables every delete button and extends the lock hint while a run is active', () => {
    const { onDelete } = renderPanel({ activeRun: true });
    const items = screen.getAllByTestId('version-item');
    items.forEach((item) => {
      expect(within(item).getByTestId('version-delete-button')).toBeDisabled();
    });
    // active version keeps its own reason; other versions explain the run lock
    expect(within(items[1]).getByTestId('version-delete-button')).toHaveAttribute(
      'title',
      '当前激活版本不可删除，请先切换到其他版本',
    );
    expect(within(items[0]).getByTestId('version-delete-button')).toHaveAttribute(
      'title',
      '应用正在运行，暂不能删除版本',
    );
    const hint = screen.getByTestId('version-lock-hint');
    expect(hint).toHaveTextContent('版本切换暂时锁定');
    expect(hint).toHaveTextContent('版本删除也不可用');

    fireEvent.click(within(items[0]).getByTestId('version-delete-button'));
    expect(onDelete).not.toHaveBeenCalled();
  });

  it('disables every delete button while a version switch is in flight', () => {
    const { onDelete } = renderPanel({ switchingVersionId: 'ver-0' });
    const items = screen.getAllByTestId('version-item');
    items.forEach((item) => {
      expect(within(item).getByTestId('version-delete-button')).toBeDisabled();
    });
    expect(within(items[2]).getByTestId('version-delete-button')).toHaveAttribute(
      'title',
      '正在切换版本，暂不能删除版本',
    );
    fireEvent.click(within(items[2]).getByTestId('version-delete-button'));
    expect(onDelete).not.toHaveBeenCalled();
  });

  it('disables the delete button of the version being deleted and shows a deleting state', () => {
    const { onDelete } = renderPanel({ deletingVersionId: 'ver-0' });
    const items = screen.getAllByTestId('version-item');
    const deletingButton = within(items[0]).getByTestId('version-delete-button');
    expect(deletingButton).toBeDisabled();
    expect(deletingButton).toHaveAttribute('title', '正在删除该版本…');
    fireEvent.click(deletingButton);
    expect(onDelete).not.toHaveBeenCalled();
  });

  it('shows an empty state when no versions exist', () => {
    renderPanel({ versions: [] });
    expect(screen.queryByTestId('version-list')).not.toBeInTheDocument();
    expect(screen.getByText('还没有版本记录。')).toBeInTheDocument();
  });
});
