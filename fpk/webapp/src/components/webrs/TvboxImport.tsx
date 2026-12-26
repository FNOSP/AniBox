/* TVBox 配置单链接导入组件（Web 端与桌面端对齐，抓取解析走 Go 后端 tvbox_import）。 */
import { useState } from "react";
import { invoke } from "../../platform";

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

export function TvboxImport({
  disabled = false,
  onImported,
}: {
  disabled?: boolean;
  onImported: () => void | Promise<void>;
}) {
  const [url, setUrl] = useState("");
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [res, setRes] = useState<TvboxImportResult | null>(null);
  const [applyMsg, setApplyMsg] = useState("");

  const run = async (apply: boolean) => {
    const u = url.trim();
    if (!u || busy || disabled) return;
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
        setApplyMsg(
          vodTotal > 0
            ? `已导入 ${vodTotal} 个点播源，请到源列表中勾选启用`
            : "当前配置没有可导入的点播源",
        );
        await onImported();
      }
    } catch (e) {
      setErr(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };

  const xmlItems = res?.xml ?? [];
  const t4Items = res?.t4 ?? [];
  const vodCount = (res?.maccms.length ?? 0) + xmlItems.length + t4Items.length;
  const previewable = !!(res && !res.applied);
  const hasImportable = previewable && vodCount > 0;

  return (
    <div className="webrs-tvbox">
      <div className="webrs-mac-hint">
        支持苹果CMS（JSON/XML）与 T4 远程源，自动解包图片隐写；Android 插件源与 JS 沙箱源将自动跳过。
      </div>
      <div className="webrs-tvbox-row">
        <input
          className="spg-input"
          value={url}
          disabled={disabled || busy}
          onChange={(e) => setUrl(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") void run(false);
          }}
          placeholder="http://example.com/tv"
          spellCheck={false}
        />
        <button
          type="button"
          className="spg-btn primary"
          disabled={disabled || busy || !url.trim()}
          onClick={() => void run(false)}
        >
          {busy ? "解析中…" : "解析"}
        </button>
      </div>

      {err && <div className="wbe-alert err">{err}</div>}
      {applyMsg && <div className="wbe-alert ok">{applyMsg}</div>}

      {res && (
        <div className="webrs-tvbox-res">
          <div className="webrs-tvbox-sum">
            配置 {(res.rawBytes / 1024).toFixed(0)} KB
            {res.stego ? "（图片隐写解出）" : ""}，可导入 {vodCount} 个点播源
          </div>

          <SiteGroup title="苹果CMS 采集源" items={res.maccms} />
          <SiteGroup title="XML 采集源" items={xmlItems} />
          <SiteGroup title="T4 远程源" items={t4Items} />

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
            <div className="wbe-drawer-acts">
              <button
                type="button"
                className="spg-btn primary"
                disabled={disabled || busy}
                onClick={() => void run(true)}
              >
                {busy ? "导入中…" : "导入这些源"}
              </button>
            </div>
          )}
        </div>
      )}
    </div>
  );
}
