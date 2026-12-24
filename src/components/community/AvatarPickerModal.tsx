/* 社区头像选择弹窗：
   · 全员可从内置 Fluent 3D 表情库中选择头像或恢复默认首字母；
   · 仅管理员显示「上传自定义图片」入口，普通用户不可自定义。 */
import { useMemo, useState } from "react";
import { RotateCcw as IcoReset, Upload as IcoUpload, X as IcoX } from "@/components/icons";
import {
  PRESET_AVATARS,
  PRESET_AVATAR_GROUPS,
  presetAvatarUrl,
} from "../../lib/presetAvatars";

export function AvatarPickerModal({
  currentAvatarKey,
  isAdmin,
  busy,
  error,
  onSelectPreset,
  onResetDefault,
  onUploadCustom,
  onClose,
}: {
  currentAvatarKey: string;
  isAdmin: boolean;
  busy: boolean;
  error?: string;
  onSelectPreset: (presetKey: string) => void;
  onResetDefault: () => void;
  onUploadCustom?: () => void;
  onClose: () => void;
}) {
  const [group, setGroup] = useState<string>("全部");

  const activePreset = currentAvatarKey.startsWith("preset:")
    ? currentAvatarKey.slice(7)
    : "";

  const filtered = useMemo(
    () => (group === "全部" ? PRESET_AVATARS : PRESET_AVATARS.filter((item) => item.zh === group)),
    [group],
  );

  return (
    <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && !busy && onClose()}>
      <div className="dhub-modal cv2-avapick-modal" role="dialog" aria-modal="true" aria-label="选择头像">
        <div className="dhub-modal-hd">
          <h3>选择头像</h3>
          <button
            type="button"
            className="dhub-icon-btn"
            onClick={onClose}
            disabled={busy}
            aria-label="关闭"
          >
            <IcoX size={16} />
          </button>
        </div>

        <div className="cv2-avapick-body">
          <div className="cv2-avapick-groups" role="tablist" aria-label="头像分类">
            <button
              type="button"
              role="tab"
              aria-selected={group === "全部"}
              className={`cv2-avapick-pill${group === "全部" ? " on" : ""}`}
              onClick={() => setGroup("全部")}
            >
              全部
            </button>
            {PRESET_AVATAR_GROUPS.map((g) => (
              <button
                key={g}
                type="button"
                role="tab"
                aria-selected={group === g}
                className={`cv2-avapick-pill${group === g ? " on" : ""}`}
                onClick={() => setGroup(g)}
              >
                {g}
              </button>
            ))}
          </div>

          {error && <div className="set-warn cv2-warn">{error}</div>}

          <div className="cv2-avapick-grid">
            {filtered.map((item) => {
              const selected = activePreset === item.key;
              return (
                <button
                  key={item.key}
                  type="button"
                  className={`cv2-avapick-item${selected ? " on" : ""}`}
                  disabled={busy}
                  title={item.name}
                  aria-label={item.name}
                  aria-pressed={selected}
                  onClick={() => onSelectPreset(item.key)}
                >
                  <img
                    src={presetAvatarUrl(item.key)}
                    alt=""
                    loading="lazy"
                    draggable={false}
                  />
                </button>
              );
            })}
          </div>
        </div>

        <div className="cv2-avapick-ft">
          {currentAvatarKey ? (
            <button
              type="button"
              className="dhub-btn-ghost"
              disabled={busy}
              onClick={onResetDefault}
            >
              <IcoReset size={13} />
              恢复默认
            </button>
          ) : (
            <span />
          )}
          {isAdmin && onUploadCustom && (
            <button
              type="button"
              className="pl-solid pl-h-sm"
              disabled={busy}
              onClick={onUploadCustom}
            >
              <IcoUpload size={13} />
              {busy ? "处理中…" : "上传自定义图片"}
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
