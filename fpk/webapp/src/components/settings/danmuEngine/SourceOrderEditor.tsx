// components/settings/danmuEngine/SourceOrderEditor.tsx —— 平台源顺序、多源合并组与优选平台可视化编辑器。
import { useState } from "react";
import {
  ChevronLeft as IcoLeft,
  ChevronRight as IcoRight,
  Plus as IcoPlus,
  Trash2 as IcoTrash,
  X as IcoX,
} from "@/components/icons";
import {
  DEFAULT_MAIN_SOURCES,
  PLATFORM_CATALOG,
  PLATFORM_LABEL_MAP,
  SOURCE_CATALOG,
  SOURCE_LABEL_MAP,
} from "../../../lib/builtinDanmu/catalog";

function parseCsvList(raw: string): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  for (const seg of raw.split(",")) {
    const t = seg.trim();
    if (t && !seen.has(t)) {
      seen.add(t);
      out.push(t);
    }
  }
  return out;
}

/** SOURCE_ORDER 可视化顺序与启用编辑器 */
export function SourceOrderEditor({
  value,
  disabled,
  onChange,
}: {
  value: string;
  disabled: boolean;
  onChange: (next: string) => void;
}) {
  const selected = parseCsvList(value);
  const selectedSet = new Set(selected);

  const commit = (list: string[]) => onChange(list.join(","));

  const toggle = (id: string) => {
    if (disabled) return;
    if (selectedSet.has(id)) {
      commit(selected.filter((x) => x !== id));
    } else {
      commit([...selected, id]);
    }
  };

  const move = (idx: number, delta: number) => {
    if (disabled) return;
    const target = idx + delta;
    if (target < 0 || target >= selected.length) return;
    const next = [...selected];
    const [item] = next.splice(idx, 1);
    next.splice(target, 0, item);
    commit(next);
  };

  return (
    <div className="dme-order-editor">
      <div className="dme-order-toolbar">
        <span className="dme-sub-label">查询优先级（已启用 {selected.length} 项）</span>
        {!disabled && (
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              onClick={() => commit(DEFAULT_MAIN_SOURCES)}
            >
              国内高速推荐
            </button>
            <button
              type="button"
              className="spg-btn"
              onClick={() => commit(SOURCE_CATALOG.map((s) => s.id))}
            >
              全选
            </button>
            <button type="button" className="spg-btn" onClick={() => commit([])}>
              清空
            </button>
          </div>
        )}
      </div>

      {selected.length > 0 ? (
        <div className="dme-order-queue">
          {selected.map((id, idx) => (
            <div className="dme-order-pill" key={id}>
              <span className="dme-order-idx">{idx + 1}</span>
              <span className="dme-order-name">{SOURCE_LABEL_MAP[id] || id}</span>
              {!disabled && (
                <span className="dme-order-acts">
                  <button
                    type="button"
                    className="dme-icon-tiny"
                    disabled={idx === 0}
                    title="前移"
                    aria-label={`前移 ${SOURCE_LABEL_MAP[id] || id}`}
                    onClick={() => move(idx, -1)}
                  >
                    <IcoLeft size={12} />
                  </button>
                  <button
                    type="button"
                    className="dme-icon-tiny"
                    disabled={idx === selected.length - 1}
                    title="后移"
                    aria-label={`后移 ${SOURCE_LABEL_MAP[id] || id}`}
                    onClick={() => move(idx, 1)}
                  >
                    <IcoRight size={12} />
                  </button>
                  <button
                    type="button"
                    className="dme-icon-tiny"
                    title="移除"
                    aria-label={`移除 ${SOURCE_LABEL_MAP[id] || id}`}
                    onClick={() => toggle(id)}
                  >
                    <IcoX size={12} />
                  </button>
                </span>
              )}
            </div>
          ))}
        </div>
      ) : (
        <div className="dme-empty-hint">未启用任何平台源，引擎将回退默认源列表</div>
      )}

      <div className="dme-source-pool">
        {SOURCE_CATALOG.map((src) => {
          const on = selectedSet.has(src.id);
          return (
            <button
              key={src.id}
              type="button"
              disabled={disabled}
              className={`spg-chip${on ? " on" : ""}`}
              onClick={() => toggle(src.id)}
              title={src.id}
            >
              <span>{src.label}</span>
            </button>
          );
        })}
      </div>
    </div>
  );
}

interface MergeGroup {
  primary: string;
  secondaries: string[];
}

function parseMergeGroups(raw: string): MergeGroup[] {
  const out: MergeGroup[] = [];
  for (const seg of raw.split(/[,;]/)) {
    const parts = seg
      .split("&")
      .map((s) => s.trim())
      .filter(Boolean);
    if (parts.length === 0) continue;
    const primary = parts[0];
    const secondaries = [...new Set(parts.slice(1).filter((s) => s !== primary))];
    out.push({ primary, secondaries });
  }
  return out;
}

function serializeMergeGroups(groups: MergeGroup[]): string {
  return groups
    .filter((g) => g.primary)
    .map((g) => [g.primary, ...g.secondaries].join("&"))
    .join(",");
}

const MERGEABLE_SOURCES = SOURCE_CATALOG.filter((s) => s.mergeable);

/** MERGE_SOURCE_PAIRS 可视化多源合并构建器 */
export function MergePairsEditor({
  value,
  disabled,
  onChange,
}: {
  value: string;
  disabled: boolean;
  onChange: (next: string) => void;
}) {
  const groups = parseMergeGroups(value);
  const [adding, setAdding] = useState(false);
  const [draftPrimary, setDraftPrimary] = useState("dandan");
  const [draftSubs, setDraftSubs] = useState<string[]>(["bilibili"]);

  const commit = (next: MergeGroup[]) => onChange(serializeMergeGroups(next));

  const toggleDraftSub = (id: string) => {
    if (id === draftPrimary) return;
    setDraftSubs((prev) =>
      prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id],
    );
  };

  const confirmAdd = () => {
    if (!draftPrimary) return;
    commit([
      ...groups,
      { primary: draftPrimary, secondaries: draftSubs.filter((s) => s !== draftPrimary) },
    ]);
    setAdding(false);
  };

  const removeGroup = (idx: number) => {
    commit(groups.filter((_, i) => i !== idx));
  };

  return (
    <div className="dme-merge-editor">
      <div className="dme-order-toolbar">
        <span className="dme-sub-label">已配置 {groups.length} 组合并策略</span>
        {!disabled && (
          <button
            type="button"
            className="spg-btn"
            onClick={() => setAdding((v) => !v)}
          >
            <IcoPlus size={13} />
            <span>{adding ? "收起" : "添加合并组"}</span>
          </button>
        )}
      </div>

      {groups.length > 0 && (
        <div className="dme-merge-list">
          {groups.map((grp, idx) => (
            <div className="dme-merge-row" key={`${grp.primary}-${idx}`}>
              <div className="dme-merge-flow">
                <span className="dme-badge is-accent">
                  主源 {SOURCE_LABEL_MAP[grp.primary] || grp.primary}
                </span>
                {grp.secondaries.length > 0 ? (
                  grp.secondaries.map((sub) => (
                    <span className="dme-badge" key={sub}>
                      + {SOURCE_LABEL_MAP[sub] || sub}
                    </span>
                  ))
                ) : (
                  <span className="dme-sub-label">单源独立保留</span>
                )}
              </div>
              {!disabled && (
                <button
                  type="button"
                  className="dme-icon-tiny is-danger"
                  title="删除合并组"
                  aria-label="删除合并组"
                  onClick={() => removeGroup(idx)}
                >
                  <IcoTrash size={13} />
                </button>
              )}
            </div>
          ))}
        </div>
      )}

      {!disabled && adding && (
        <div className="spg-subpanel">
          <div className="dme-field-inline">
            <span className="dme-sub-label">主源</span>
            <select
              className="spg-input dme-select"
              value={draftPrimary}
              onChange={(e) => {
                const nextP = e.target.value;
                setDraftPrimary(nextP);
                setDraftSubs((prev) => prev.filter((x) => x !== nextP));
              }}
            >
              {MERGEABLE_SOURCES.map((s) => (
                <option key={s.id} value={s.id}>
                  {s.label} ({s.id})
                </option>
              ))}
            </select>
          </div>
          <div className="dme-sub-label">选择并入主源的副源（留空则单源保留）</div>
          <div className="dme-source-pool">
            {MERGEABLE_SOURCES.filter((s) => s.id !== draftPrimary).map((s) => {
              const on = draftSubs.includes(s.id);
              return (
                <button
                  key={s.id}
                  type="button"
                  className={`spg-chip${on ? " on" : ""}`}
                  onClick={() => toggleDraftSub(s.id)}
                >
                  {s.label}
                </button>
              );
            })}
          </div>
          <div className="spg-inline-group">
            <button type="button" className="spg-btn is-primary" onClick={confirmAdd}>
              确认添加
            </button>
            <button type="button" className="spg-btn" onClick={() => setAdding(false)}>
              取消
            </button>
          </div>
        </div>
      )}

      <input
        type="text"
        className="spg-input"
        value={value}
        disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
        placeholder="表达式同步编辑，例如 dandan&bilibili,renren&hanjutv"
      />
    </div>
  );
}

/** PLATFORM_ORDER 自动匹配优选平台排序编辑器 */
export function PlatformOrderEditor({
  value,
  disabled,
  onChange,
}: {
  value: string;
  disabled: boolean;
  onChange: (next: string) => void;
}) {
  const selected = parseCsvList(value);
  const selectedSet = new Set(selected);

  const commit = (list: string[]) => onChange(list.join(","));

  const toggle = (id: string) => {
    if (disabled) return;
    if (selectedSet.has(id)) {
      commit(selected.filter((x) => x !== id));
    } else {
      commit([...selected, id]);
    }
  };

  const move = (idx: number, delta: number) => {
    if (disabled) return;
    const target = idx + delta;
    if (target < 0 || target >= selected.length) return;
    const next = [...selected];
    const [item] = next.splice(idx, 1);
    next.splice(target, 0, item);
    commit(next);
  };

  const formatPlatformLabel = (token: string) =>
    token
      .split("&")
      .map((p) => PLATFORM_LABEL_MAP[p] || p)
      .join(" + ");

  return (
    <div className="dme-order-editor">
      {selected.length > 0 && (
        <div className="dme-order-queue">
          {selected.map((id, idx) => (
            <div className="dme-order-pill" key={id}>
              <span className="dme-order-idx">{idx + 1}</span>
              <span className="dme-order-name">{formatPlatformLabel(id)}</span>
              {!disabled && (
                <span className="dme-order-acts">
                  <button
                    type="button"
                    className="dme-icon-tiny"
                    disabled={idx === 0}
                    onClick={() => move(idx, -1)}
                    aria-label="前移"
                  >
                    <IcoLeft size={12} />
                  </button>
                  <button
                    type="button"
                    className="dme-icon-tiny"
                    disabled={idx === selected.length - 1}
                    onClick={() => move(idx, 1)}
                    aria-label="后移"
                  >
                    <IcoRight size={12} />
                  </button>
                  <button
                    type="button"
                    className="dme-icon-tiny"
                    onClick={() => toggle(id)}
                    aria-label="移除"
                  >
                    <IcoX size={12} />
                  </button>
                </span>
              )}
            </div>
          ))}
        </div>
      )}

      <div className="dme-source-pool">
        {PLATFORM_CATALOG.map((p) => {
          const on = selectedSet.has(p.id);
          return (
            <button
              key={p.id}
              type="button"
              disabled={disabled}
              className={`spg-chip${on ? " on" : ""}`}
              onClick={() => toggle(p.id)}
              title={p.id}
            >
              {p.label}
            </button>
          );
        })}
      </div>

      <input
        type="text"
        className="spg-input"
        value={value}
        disabled={disabled}
        onChange={(e) => onChange(e.target.value)}
        placeholder="支持单平台或组合平台，例如 qiyi,bilibili1,dandan&animeko"
      />
    </div>
  );
}
