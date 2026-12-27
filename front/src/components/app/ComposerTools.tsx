'use client';

import Link from 'next/link';
import { useEffect, useRef, useState, type ChangeEvent } from 'react';
import { Check, ImagePlus, Loader2, Plug, Sparkles, X } from 'lucide-react';
import type { AppAttachmentVO } from '@/api/app';

export type ComposerListStatus = 'loading' | 'ready' | 'error';

export interface ComposerToolOption {
  id: string;
  name: string;
  description?: string | null;
}

export interface ComposerMountItem {
  id: string;
  name: string;
}

/** A dialog image that is either still uploading or ready to be sent. */
export interface PendingImage {
  /** Local, stable key used for rendering / removal while the upload runs. */
  key: string;
  fileName: string;
  /** App the attachment was uploaded to (used to clean up unsent uploads safely). */
  appId: string;
  /** Local object URL (when `URL.createObjectURL` is available); may be null. */
  previewUrl: string | null;
  uploading: boolean;
  attachment: AppAttachmentVO | null;
}

/* -------------------------------------------------------------------------- */
/* Mounted Skill / MCP chips                                                   */
/* -------------------------------------------------------------------------- */

interface ComposerMountsProps {
  skills: ComposerMountItem[];
  mcpConfigs: ComposerMountItem[];
  onRemoveSkill: (id: string) => void;
  onRemoveMcp: (id: string) => void;
  disabled?: boolean;
}

export function ComposerMounts({
  skills,
  mcpConfigs,
  onRemoveSkill,
  onRemoveMcp,
  disabled = false,
}: ComposerMountsProps) {
  if (skills.length === 0 && mcpConfigs.length === 0) {
    return null;
  }
  return (
    <div className="composer-mounts" data-testid="composer-mounts">
      {skills.map((item) => (
        <span
          key={`skill-${item.id}`}
          className="composer-chip composer-chip-skill"
          data-testid="composer-skill-chip"
          data-skill-id={item.id}
          title={`Skill · ${item.name}`}
        >
          <span className="composer-chip-text">Skill · {item.name}</span>
          <button
            type="button"
            className="composer-chip-remove"
            disabled={disabled}
            onClick={() => onRemoveSkill(item.id)}
            aria-label={`移除 Skill ${item.name}`}
            title={`移除 Skill ${item.name}`}
          >
            <X size={12} aria-hidden="true" />
          </button>
        </span>
      ))}
      {mcpConfigs.map((item) => (
        <span
          key={`mcp-${item.id}`}
          className="composer-chip composer-chip-mcp"
          data-testid="composer-mcp-chip"
          data-mcp-id={item.id}
          title={`MCP · ${item.name}`}
        >
          <span className="composer-chip-text">MCP · {item.name}</span>
          <button
            type="button"
            className="composer-chip-remove"
            disabled={disabled}
            onClick={() => onRemoveMcp(item.id)}
            aria-label={`移除 MCP ${item.name}`}
            title={`移除 MCP ${item.name}`}
          >
            <X size={12} aria-hidden="true" />
          </button>
        </span>
      ))}
    </div>
  );
}

/* -------------------------------------------------------------------------- */
/* Pending image thumbnails                                                    */
/* -------------------------------------------------------------------------- */

interface ComposerImagePreviewsProps {
  images: PendingImage[];
  onRemove: (key: string) => void;
  disabled?: boolean;
}

export function ComposerImagePreviews({ images, onRemove, disabled = false }: ComposerImagePreviewsProps) {
  if (images.length === 0) {
    return null;
  }
  return (
    <div className="composer-images" data-testid="composer-images">
      {images.map((image) => (
        <div
          key={image.key}
          className={`composer-image-item${image.uploading ? ' is-uploading' : ''}`}
          data-testid="composer-image-preview"
          data-file-name={image.fileName}
          data-uploading={image.uploading ? 'true' : 'false'}
        >
          {image.previewUrl ? (
            <img className="composer-image-thumb" src={image.previewUrl} alt={image.fileName} />
          ) : (
            <span className="composer-image-thumb composer-image-thumb-empty" aria-hidden="true">
              <ImagePlus size={16} />
            </span>
          )}
          {image.uploading ? (
            <span className="composer-image-loading" role="status" aria-label="图片上传中" title="图片上传中…">
              <Loader2 size={14} className="spin" aria-hidden="true" />
            </span>
          ) : null}
          <button
            type="button"
            className="composer-image-remove"
            data-testid="composer-image-remove"
            disabled={disabled}
            onClick={() => onRemove(image.key)}
            aria-label={`移除图片 ${image.fileName}`}
            title={`移除图片 ${image.fileName}`}
          >
            <X size={11} aria-hidden="true" />
          </button>
        </div>
      ))}
    </div>
  );
}

/* -------------------------------------------------------------------------- */
/* Toolbar: Skill / MCP menus + image picker                                   */
/* -------------------------------------------------------------------------- */

interface ComposerMenuProps {
  kind: 'skill' | 'mcp';
  options: ComposerToolOption[];
  status: ComposerListStatus;
  selectedIds: string[];
  onToggle: (id: string) => void;
}

function ComposerMenu({ kind, options, status, selectedIds, onToggle }: ComposerMenuProps) {
  const isSkill = kind === 'skill';
  const prefix = isSkill ? 'composer-skill' : 'composer-mcp';
  const label = isSkill ? 'Skill' : 'MCP';
  const manageHref = isSkill ? '/console/skills' : '/console/mcp-configs';
  const manageLabel = isSkill ? '管理 Skill' : '管理 MCP 配置';
  return (
    <div
      className="composer-menu"
      data-testid={`${prefix}-menu`}
      role="menu"
      aria-label={`选择要挂载的 ${label}`}
    >
      <div className="composer-menu-head">
        <span className="composer-menu-title">挂载 {label}</span>
        <span className="composer-menu-hint">可多选，随本轮发送生效</span>
      </div>
      <div className="composer-menu-list">
        {options.length === 0 && status === 'loading' ? (
          <div className="composer-menu-empty" data-testid={`${prefix}-empty`}>
            正在加载 {label} 列表…
          </div>
        ) : options.length === 0 && status === 'error' ? (
          <div className="composer-menu-empty" data-testid={`${prefix}-empty`}>
            {label} 列表加载失败，请稍后重试
          </div>
        ) : options.length === 0 ? (
          <div className="composer-menu-empty" data-testid={`${prefix}-empty`}>
            暂无可用 {label}
          </div>
        ) : (
          options.map((option) => {
            const selected = selectedIds.includes(option.id);
            return (
              <button
                key={option.id}
                type="button"
                role="menuitemcheckbox"
                aria-checked={selected}
                className={`composer-menu-option${selected ? ' is-selected' : ''}`}
                data-testid={`${prefix}-option`}
                {...(isSkill ? { 'data-skill-id': option.id } : { 'data-mcp-id': option.id })}
                onClick={() => onToggle(option.id)}
              >
                <span className="composer-menu-check" aria-hidden="true">
                  {selected ? <Check size={13} /> : null}
                </span>
                <span className="composer-menu-text">
                  <span className="composer-menu-name">{option.name}</span>
                  {option.description ? <span className="composer-menu-desc">{option.description}</span> : null}
                </span>
              </button>
            );
          })
        )}
      </div>
      <div className="composer-menu-foot">
        <Link href={manageHref} className="composer-menu-manage" data-testid={`${prefix}-manage`}>
          {manageLabel}
        </Link>
      </div>
    </div>
  );
}

interface ComposerToolbarProps {
  skillOptions: ComposerToolOption[];
  mcpOptions: ComposerToolOption[];
  skillListStatus: ComposerListStatus;
  mcpListStatus: ComposerListStatus;
  selectedSkillIds: string[];
  selectedMcpIds: string[];
  disabled: boolean;
  onToggleSkill: (id: string) => void;
  onToggleMcp: (id: string) => void;
  onImageFilesSelected: (files: File[]) => void;
}

export function ComposerToolbar({
  skillOptions,
  mcpOptions,
  skillListStatus,
  mcpListStatus,
  selectedSkillIds,
  selectedMcpIds,
  disabled,
  onToggleSkill,
  onToggleMcp,
  onImageFilesSelected,
}: ComposerToolbarProps) {
  const [skillMenuOpen, setSkillMenuOpen] = useState(false);
  const [mcpMenuOpen, setMcpMenuOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement | null>(null);
  const fileInputRef = useRef<HTMLInputElement | null>(null);

  // The composer is locked while a run is active / a conversation is switching;
  // an open menu must not stay interactable in that state.
  useEffect(() => {
    if (disabled) {
      setSkillMenuOpen(false);
      setMcpMenuOpen(false);
    }
  }, [disabled]);

  useEffect(() => {
    if (!skillMenuOpen && !mcpMenuOpen) {
      return;
    }
    const closeMenus = () => {
      setSkillMenuOpen(false);
      setMcpMenuOpen(false);
    };
    const handlePointerDown = (event: MouseEvent | TouchEvent) => {
      const root = rootRef.current;
      if (root && event.target instanceof Node && root.contains(event.target)) {
        return;
      }
      closeMenus();
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        closeMenus();
      }
    };
    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('touchstart', handlePointerDown);
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('touchstart', handlePointerDown);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, [skillMenuOpen, mcpMenuOpen]);

  const handleSkillButton = () => {
    setMcpMenuOpen(false);
    setSkillMenuOpen((open) => !open);
  };

  const handleMcpButton = () => {
    setSkillMenuOpen(false);
    setMcpMenuOpen((open) => !open);
  };

  const handleFileChange = (event: ChangeEvent<HTMLInputElement>) => {
    const input = event.currentTarget;
    const files = Array.from(input.files ?? []);
    // Allow picking the same file again in a later selection.
    try {
      input.value = '';
    } catch {
      // ignore environments that forbid resetting the file input
    }
    if (files.length > 0) {
      onImageFilesSelected(files);
    }
  };

  return (
    <div className="composer-tools" ref={rootRef}>
      <div className="composer-tool-row">
        <button
          type="button"
          className={`composer-tool-btn${skillMenuOpen ? ' is-open' : ''}`}
          data-testid="composer-skill-button"
          aria-haspopup="menu"
          aria-expanded={skillMenuOpen}
          disabled={disabled}
          onClick={handleSkillButton}
          title="挂载 Skill：为本轮构建启用指定 Skill"
        >
          <Sparkles size={13} aria-hidden="true" />
          <span>挂载 Skill</span>
          {selectedSkillIds.length > 0 ? (
            <span className="composer-tool-count" data-testid="composer-skill-count">
              {selectedSkillIds.length}
            </span>
          ) : null}
        </button>
        <button
          type="button"
          className={`composer-tool-btn${mcpMenuOpen ? ' is-open' : ''}`}
          data-testid="composer-mcp-button"
          aria-haspopup="menu"
          aria-expanded={mcpMenuOpen}
          disabled={disabled}
          onClick={handleMcpButton}
          title="挂载 MCP：为本轮构建注册所选 MCP 工具"
        >
          <Plug size={13} aria-hidden="true" />
          <span>挂载 MCP</span>
          {selectedMcpIds.length > 0 ? (
            <span className="composer-tool-count" data-testid="composer-mcp-count">
              {selectedMcpIds.length}
            </span>
          ) : null}
        </button>
        <button
          type="button"
          className="composer-tool-btn"
          data-testid="composer-image-button"
          disabled={disabled}
          onClick={() => fileInputRef.current?.click()}
          title="添加图片：每次最多 4 张，单张不超过 5MB"
        >
          <ImagePlus size={13} aria-hidden="true" />
          <span>添加图片</span>
        </button>
      </div>

      {skillMenuOpen ? (
        <ComposerMenu
          kind="skill"
          options={skillOptions}
          status={skillListStatus}
          selectedIds={selectedSkillIds}
          onToggle={onToggleSkill}
        />
      ) : null}
      {mcpMenuOpen ? (
        <ComposerMenu
          kind="mcp"
          options={mcpOptions}
          status={mcpListStatus}
          selectedIds={selectedMcpIds}
          onToggle={onToggleMcp}
        />
      ) : null}

      <input
        ref={fileInputRef}
        type="file"
        className="composer-image-input"
        data-testid="composer-image-input"
        accept="image/png,image/jpeg,image/webp,image/gif"
        multiple
        tabIndex={-1}
        aria-hidden="true"
        onChange={handleFileChange}
      />
    </div>
  );
}
