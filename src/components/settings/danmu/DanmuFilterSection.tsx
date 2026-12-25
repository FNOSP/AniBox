import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { BLOCK_TYPE_LABELS, type FilterState } from "./danmuTypes";

export function DanmuFilterSection() {
  const mountedRef = useRef(true);
  const [filterState, setFilterState] = useState<FilterState | null>(null);
  const [filterText, setFilterText] = useState("");
  const [filterNote, setFilterNote] = useState("");
  const [filterBusy, setFilterBusy] = useState(false);

  useEffect(() => {
    mountedRef.current = true;
    invoke<FilterState & { ok: boolean }>("danmaku_filter_get")
      .then((r) => {
        if (!mountedRef.current) return;
        setFilterState({
          blockTypes: r.blockTypes ?? [],
          availableTypes: r.availableTypes ?? [],
          blacklist: r.blacklist ?? [],
        });
        setFilterText((r.blacklist ?? []).join("\n"));
      })
      .catch((e) => {
        if (mountedRef.current) setFilterNote(`读取失败：${String(e)}`);
      });
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const saveFilter = async (patch: { blockTypes?: string[]; blacklist?: string }) => {
    setFilterBusy(true);
    setFilterNote("");
    try {
      const r = await invoke<{ ok: boolean; blockTypes: string[]; blacklist: string[] }>(
        "danmaku_filter_set",
        patch,
      );
      if (!mountedRef.current) return;
      setFilterState((prev) =>
        prev ? { ...prev, blockTypes: r.blockTypes ?? [], blacklist: r.blacklist ?? [] } : prev,
      );
      setFilterNote("已保存，下次加载弹幕时生效");
    } catch (e) {
      if (mountedRef.current) setFilterNote(`保存失败：${String(e)}`);
    } finally {
      if (mountedRef.current) setFilterBusy(false);
    }
  };

  const toggleBlockType = (key: string) => {
    if (!filterState) return;
    const has = filterState.blockTypes.includes(key);
    const next = has
      ? filterState.blockTypes.filter((k) => k !== key)
      : [...filterState.blockTypes, key];
    void saveFilter({ blockTypes: next });
  };

  return (
    <>
      <div className="set-sec">弹幕屏蔽</div>
      <div className="set-row set-row-col">
        <span className="set-k">屏蔽类型</span>
        <div className="set-desc">
          勾选的类型在加载时整类丢弃。与 MPV 侧 Ctrl+K 快捷键菜单写同一份文件。
        </div>
        <div className="set-chips">
          {(filterState?.availableTypes ?? []).map((key) => {
            const on = (filterState?.blockTypes ?? []).includes(key);
            return (
              <button
                key={key}
                type="button"
                className={`set-chip${on ? " on" : ""}`}
                aria-pressed={on}
                disabled={filterBusy || !filterState}
                onClick={() => toggleBlockType(key)}
              >
                {BLOCK_TYPE_LABELS[key] ?? key}
              </button>
            );
          })}
        </div>
      </div>
      <div className="set-row set-row-col">
        <span className="set-k">屏蔽词</span>
        <textarea
          className="set-ta"
          rows={5}
          placeholder={"每行一条，按 Lua pattern 匹配\n例如：\n广告\n%d+集\n%s*第%s*%d+%s*集"}
          value={filterText}
          disabled={filterBusy || !filterState}
          onChange={(e) => setFilterText(e.target.value)}
          onBlur={() => {
            const next = filterText.trim();
            const cur = (filterState?.blacklist ?? []).join("\n");
            if (next !== cur) void saveFilter({ blacklist: filterText });
          }}
        />
        <div className="set-desc">
          用 Lua pattern 而非正则：数字写 <code>%d</code>、空白写 <code>%s</code>、
          任意字符写 <code>.</code>、重复写 <code>+</code> / <code>*</code>。
          不支持 <code>\b</code>、<code>(?=)</code>、<code>{"{n,m}"}</code>。
          失去焦点时自动保存，下次加载弹幕生效。
        </div>
      </div>
      {filterNote && (
        <div className="set-row">
          <span className="set-desc">{filterNote}</span>
        </div>
      )}
    </>
  );
}
