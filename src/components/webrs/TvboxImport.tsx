/* [lc-2336] TVBox 配置导入（单链接）。
   从 WebrsPanel 的源管理区拆出的独立组件：本组件只管「填链接 → 预览 → 导入」的交互与
   结果展示，抓取与解析全在 Rust（`tvbox_import` 命令）。 */
import { useState } from "react";
import { invoke } from "@tauri-apps/api/core";

export type TvboxSiteItem = {
  name: string;
  api: string;
  referer?: string;
  ext?: string;
  installed: boolean;
};

export type TvboxLiveItem = {
  name: string;
  url: string;
  ua?: string;
};

export type TvboxImportResult = {
  url: string;
  rawBytes: number;
  stego: boolean;
  applied: boolean;
  addedVod?: number;
  stats: {
    maccms: number;
    xml?: number;
    t4?: number;
    drpy?: number;
    csp: number;
    jar: number;
    js: number;
    other: number;
  };
  maccms: TvboxSiteItem[];
  xml?: TvboxSiteItem[];
  t4?: TvboxSiteItem[];
  drpy?: TvboxSiteItem[];
  lives: string[];
  livesDetail?: TvboxLiveItem[];
  iptvAdded: number;
  iptvOverflow: number;
  skipped: string[];
};

function SiteGroup({ title, items }: { title: string; items: TvboxSiteItem[] }) {
  if (!items.length) return null;
  return (
    <div className="webrs-tvbox-group">
      <div className="webrs-tvbox-title">
        {title}（{items.length}）
      </div>
      {items.map((m) => (
        <div key={`${m.name}-${m.api}-${m.ext ?? ""}`} className="webrs-tvbox-item">
          <span className="webrs-tvbox-name">{m.name}</span>
          {m.installed && <span className="webrs-tvbox-tag">已装</span>}
          <span className="webrs-tvbox-url" title={m.api}>
            {m.api}
          </span>
        </div>
      ))}
    </div>
  );
}

export function TvboxImport({ onImported }: { onImported: () => void | Promise<void> }) {
  const [url, setUrl] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [res, setRes] = useState<TvboxImportResult | null>(null);
  const [applyMsg, setApplyMsg] = useState("");

  const run = async (apply: boolean) => {
    const u = url.trim();
    if (!u || busy) return;
    setBusy(true);
    setErr("");
    setApplyMsg("");
    if (apply) setRes(null);
    try {
      const r = await invoke<TvboxImportResult>("tvbox_import", { url: u, apply });
      setRes(r);
      if (apply) {
        const vodTotal =
          r.maccms.length + (r.xml?.length ?? 0) + (r.t4?.length ?? 0) + (r.drpy?.length ?? 0);
        const parts: string[] = [];
        if (vodTotal) parts.push(`${vodTotal} 个点播源`);
        if (r.iptvAdded) parts.push(`${r.iptvAdded} 条直播源`);
        setApplyMsg(
          parts.length
            ? `已导入 ${parts.join("和")}，请到源列表中勾选启用`
            : "当前配置没有可导入的源",
        );
        await onImported();
      }
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  const xmlItems = res?.xml ?? [];
  const t4Items = res?.t4 ?? [];
  const drpyItems = res?.drpy ?? [];
  const vodCount = (res?.maccms.length ?? 0) + xmlItems.length + t4Items.length + drpyItems.length;
  const liveItems: TvboxLiveItem[] =
    res?.livesDetail ?? (res?.lives ?? []).map((u) => ({ name: "", url: u, ua: "" }));

  const previewable = !!(res && !res.applied);
  const hasImportable = previewable && (vodCount > 0 || liveItems.length > 0);

  return (
    <div className="webrs-tvbox">
      <div className="webrs-mac-hint">
        支持苹果CMS（JSON/XML）、T4 远程源、drpy JS 源与直播源；Android 插件源将自动跳过。
      </div>
      <div className="webrs-tvbox-row">
        <input
          className="webrs-mac-input"
          value={url}
          onChange={(e) => setUrl(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") run(false);
          }}
          placeholder="http://example.com/tv"
          spellCheck={false}
        />
        <button className="webrs-go" disabled={busy || !url.trim()} onClick={() => run(false)}>
          {busy ? "解析中…" : "解析"}
        </button>
      </div>

      {err && <div className="webrs-err">{err}</div>}
      {applyMsg && <div className="webrs-hint">{applyMsg}</div>}

      {res && (
        <div className="webrs-tvbox-res">
          <div className="webrs-tvbox-sum">
            配置 {(res.rawBytes / 1024).toFixed(0)} KB
            {res.stego ? "（图片隐写解出）" : ""}，可导入 {vodCount} 个点播源、{liveItems.length}{" "}
            条直播源
          </div>

          <SiteGroup title="苹果CMS 采集源" items={res.maccms} />
          <SiteGroup title="XML 采集源" items={xmlItems} />
          <SiteGroup title="T4 远程源" items={t4Items} />
          <SiteGroup title="drpy / JS 源" items={drpyItems} />

          {liveItems.length > 0 && (
            <div className="webrs-tvbox-group">
              <div className="webrs-tvbox-title">直播源（{liveItems.length}）</div>
              {liveItems.map((l) => (
                <div key={l.url} className="webrs-tvbox-item">
                  {l.name && <span className="webrs-tvbox-name">{l.name}</span>}
                  {l.ua && <span className="webrs-tvbox-tag">UA</span>}
                  <span className="webrs-tvbox-url" title={l.url}>
                    {l.url}
                  </span>
                </div>
              ))}
            </div>
          )}

          {res.skipped.length > 0 && (
            <div className="webrs-tvbox-group">
              <div className="webrs-tvbox-title">已跳过</div>
              {res.skipped.map((s) => (
                <div key={s} className="webrs-tvbox-skip">
                  {s}
                </div>
              ))}
            </div>
          )}

          {previewable && hasImportable && (
            <div className="webrs-add-acts">
              <button className="webrs-go" disabled={busy} onClick={() => run(true)}>
                {busy ? "导入中…" : "导入这些源"}
              </button>
            </div>
          )}
          {res.applied && res.iptvOverflow > 0 && (
            <div className="webrs-tvbox-skip">
              直播源超出上限，{res.iptvOverflow} 条未加入（设置 → 通用 → 发现页直播源最多 4 条）。
            </div>
          )}
        </div>
      )}
    </div>
  );
}
