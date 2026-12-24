import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Plus as IcoPlus, RotateCcw as IcoReset, Trash2 as IcoTrash, Wifi as IcoWifi } from "@/components/icons";
import { AppSettings } from "../../../types";

type IptvEntry = {
  url: string;
  ua: string;
};

const MAX_IPTV_SOURCES = 4;

function buildEntries(settings: AppSettings): IptvEntry[] {
  const urls = settings.iptvSources ?? [];
  const uas = settings.iptvSourceUas ?? {};
  return urls.map((u) => ({ url: u, ua: uas[u] ?? "" }));
}

export function IptvSourcesSection({
  settings,
  busy,
  onSettings,
}: {
  settings: AppSettings;
  busy: boolean;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const [entries, setEntries] = useState<IptvEntry[]>(() => buildEntries(settings));
  const [newUrl, setNewUrl] = useState("");
  const [newUa, setNewUa] = useState("");
  const [testing, setTesting] = useState(false);
  const [saving, setSaving] = useState(false);
  const [note, setNote] = useState<{ tone: "ok" | "err" | "dim"; text: string } | null>(null);

  useEffect(() => {
    setEntries(buildEntries(settings));
  }, [settings.iptvSources, settings.iptvSourceUas]);

  const persist = async (next: IptvEntry[], msg: string) => {
    setSaving(true);
    setNote(null);
    try {
      const urls = next.map((e) => e.url.trim()).filter(Boolean).slice(0, MAX_IPTV_SOURCES);
      const uaMap: Record<string, string> = {};
      for (const e of next) {
        const u = e.url.trim();
        const ua = e.ua.trim();
        if (u && ua) uaMap[u] = ua;
      }
      await onSettings({ iptvSources: urls, iptvSourceUas: uaMap });
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      setNote({ tone: "ok", text: msg });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    } finally {
      setSaving(false);
    }
  };

  const addEntry = async () => {
    const u = newUrl.trim();
    if (!u) return;
    if (entries.length >= MAX_IPTV_SOURCES) {
      setNote({ tone: "err", text: `最多支持 ${MAX_IPTV_SOURCES} 条直播源` });
      return;
    }
    if (entries.some((e) => e.url.trim() === u)) {
      setNote({ tone: "err", text: "该直播源地址已存在" });
      return;
    }
    const next = [...entries, { url: u, ua: newUa.trim() }];
    setEntries(next);
    setNewUrl("");
    setNewUa("");
    await persist(next, "已添加直播源");
  };

  const removeEntry = async (idx: number) => {
    const next = entries.filter((_, i) => i !== idx);
    setEntries(next);
    await persist(next, next.length ? "已删除直播源" : "已恢复内置公共聚合源");
  };

  const updateUa = (idx: number, ua: string) => {
    setEntries((prev) => prev.map((it, i) => (i === idx ? { ...it, ua } : it)));
  };

  const testAll = async () => {
    setTesting(true);
    setNote(null);
    try {
      const urls = entries.map((e) => e.url.trim()).filter(Boolean);
      const uas: Record<string, string> = {};
      for (const e of entries) {
        const u = e.url.trim();
        const ua = e.ua.trim();
        if (u && ua) uas[u] = ua;
      }
      const res = await invoke<string>("iptv_sources_test", { sources: urls, uas });
      setNote({ tone: "ok", text: res });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    } finally {
      setTesting(false);
    }
  };

  const resetDefault = async () => {
    setEntries([]);
    await persist([], "已恢复内置公共聚合源");
  };

  const defaults = settings.iptvDefaultSources ?? [];

  return (
    <div className="src-stack">
      <div className="src-bar">
        <span className="src-list-count">
          自定义源 {entries.length} / {MAX_IPTV_SOURCES}
        </span>
        <div className="src-tools">
          <button
            type="button"
            className="set-btn"
            disabled={testing || busy}
            onClick={() => void testAll()}
          >
            <IcoWifi size={13} strokeWidth={2} />
            {testing ? "测试中…" : "测试连通性"}
          </button>
          {entries.length > 0 && (
            <>
              <button
                type="button"
                className="set-btn primary"
                disabled={saving || busy}
                onClick={() => void persist(entries, "已保存直播源配置")}
              >
                {saving ? "保存中…" : "保存"}
              </button>
              <button
                type="button"
                className="set-btn"
                disabled={saving || busy}
                onClick={() => void resetDefault()}
              >
                <IcoReset size={13} strokeWidth={2} />
                恢复默认
              </button>
            </>
          )}
        </div>
      </div>

      {/* 直播源卡片列表 */}
      <div className="set-group">
        {entries.length === 0 ? (
          <div className="src-empty">
            当前使用内置公共聚合源
            {defaults.length > 0 ? `（${defaults.length} 条）` : ""}，添加自定义源后将优先使用自定义列表
          </div>
        ) : (
          <div className="src-list">
            {entries.map((entry, idx) => (
              <div key={`${entry.url}-${idx}`} className="src-iptv-row">
                <div className="src-iptv-main">
                  <div className="src-iptv-url" title={entry.url}>
                    {entry.url}
                  </div>
                  <input
                    className="set-input src-iptv-ua"
                    placeholder="自定义 User-Agent（可选，例如 okHttp/Mod-1.5.0.0）"
                    value={entry.ua}
                    disabled={busy || saving}
                    onChange={(e) => updateUa(idx, e.target.value)}
                    onBlur={() => void persist(entries, "已更新 User-Agent")}
                  />
                </div>
                <button
                  type="button"
                  className="src-icon-btn"
                  title="删除此直播源"
                  disabled={saving || busy}
                  onClick={() => void removeEntry(idx)}
                >
                  <IcoTrash size={14} strokeWidth={1.8} />
                </button>
              </div>
            ))}
          </div>
        )}
      </div>

      {/* 新增直播源 */}
      {entries.length < MAX_IPTV_SOURCES && (
        <div className="set-group src-drawer">
          <div className="src-form-grid">
            <input
              className="set-input"
              placeholder="直播源地址（支持 M3U、TXT、JSON/lives、.php 网关或单路 .m3u8）"
              value={newUrl}
              disabled={busy || saving}
              onChange={(e) => setNewUrl(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") void addEntry();
              }}
            />
            <input
              className="set-input"
              placeholder="自定义 User-Agent（可选）"
              value={newUa}
              disabled={busy || saving}
              onChange={(e) => setNewUa(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") void addEntry();
              }}
            />
          </div>
          <div className="set-actions">
            <button
              type="button"
              className="set-btn primary"
              disabled={!newUrl.trim() || saving || busy}
              onClick={() => void addEntry()}
            >
              <IcoPlus size={13} strokeWidth={2} />
              添加直播源
            </button>
          </div>
        </div>
      )}

      {note && <div className={`src-alert ${note.tone}`}>{note.text}</div>}
    </div>
  );
}
