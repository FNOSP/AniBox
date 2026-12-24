/* 应用内「字幕搜索与下载」弹窗：
   · 飞牛官方字幕搜索（POST /v/api/v1/subtitle/search + /download，下载直落 NAS 媒体库并支持播放器即时挂载）；
   · 全网六源字幕搜索（迅雷 / assrt / OpenSubtitles / SubHD / ACG / 光鸭，下载后浏览器即时解码挂载）。 */
import { useCallback, useEffect, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { invoke } from "@/platform";
import { Captions as IcoCaptionsL, Download as IcoDlL, Search as IcoSearchL, X as IcoXL } from "@/components/icons";

type SubItem = {
  kind: "fnos" | "xunlei" | "assrt" | "osub" | "acgrip" | "subhd" | "guangya" | string;
  id: string;
  title: string;
  hint: string;
};

type DownloadResp = { path?: string; title?: string; mounted?: boolean; data?: string };

export interface NasDownloadedSubtitle {
  guid: string;
  title: string;
  format: string;
  language: string;
}

export interface BytesDownloadedSubtitle {
  title: string;
  dataBase64: string;
}

const KIND_LABEL: Record<string, string> = {
  fnos: "飞牛",
  xunlei: "迅雷",
  assrt: "assrt",
  osub: "OpenSubs",
  acgrip: "ACG",
  subhd: "SubHD",
  guangya: "光鸭",
};

const FNOS_LANGS: Array<{ code: string; label: string }> = [
  { code: "zh-CN", label: "简体中文" },
  { code: "zh-TW", label: "繁体中文" },
  { code: "en", label: "英语" },
  { code: "ja", label: "日语" },
];

export function SubtitlePickerModal({
  defaultQuery,
  mediaGuid,
  portalContainer,
  onNasSubtitleDownloaded,
  onSubtitleBytesDownloaded,
  onClose,
}: {
  defaultQuery: string;
  mediaGuid?: string;
  portalContainer?: HTMLElement | null;
  onNasSubtitleDownloaded?: (sub: NasDownloadedSubtitle) => void;
  onSubtitleBytesDownloaded?: (sub: BytesDownloadedSubtitle) => void;
  onClose: () => void;
}) {
  const hasFnos = Boolean(mediaGuid && mediaGuid.trim());
  const [tab, setTab] = useState<"fnos" | "web">(hasFnos ? "fnos" : "web");
  const [lan, setLan] = useState("zh-CN");
  const [query, setQuery] = useState(defaultQuery);
  const [items, setItems] = useState<SubItem[]>([]);
  const [loading, setLoading] = useState(false);
  const [downloading, setDownloading] = useState<string>("");
  const [err, setErr] = useState("");
  const [notice, setNotice] = useState("");
  const alive = useRef(true);
  const searchSeqRef = useRef(0);

  const searchFnos = useCallback(
    async (targetLan: string) => {
      if (!mediaGuid?.trim()) return;
      const seq = ++searchSeqRef.current;
      setLoading(true);
      setErr("");
      setNotice("");
      try {
        const r = await invoke<any>("fnos_subtitle_search", {
          mediaGuid: mediaGuid.trim(),
          lan: targetLan,
        });
        if (!alive.current || searchSeqRef.current !== seq) return;
        const rawList = Array.isArray(r?.subtitles)
          ? r.subtitles
          : Array.isArray(r?.data?.subtitles)
            ? r.data.subtitles
            : Array.isArray(r?.items)
              ? r.items
              : [];
        const mapped: SubItem[] = rawList
          .map((s: any) => {
            const trimId = String(s?.trim_id ?? s?.trimId ?? s?.id ?? "").trim();
            if (!trimId) return null;
            // 飞牛 /v/api/v1/subtitle/search 返回的真实文件名字段是 filename（见 fntv_nas_sub.lua:157）
            const title = String(
              s?.filename ?? s?.file_name ?? s?.name ?? s?.title ?? trimId,
            ).trim() || trimId;
            const fmt = String(s?.format ?? s?.ext ?? "").trim().toUpperCase();
            const src = String(s?.source ?? "").trim();
            const dlCount = Number(s?.download ?? 0);
            const hint = [
              fmt,
              src,
              dlCount > 0 ? `下载 ${dlCount} 次` : "",
            ]
              .filter(Boolean)
              .join(" ");
            return { kind: "fnos", id: trimId, title, hint };
          })
          .filter((x: SubItem | null): x is SubItem => x !== null);
        setItems(mapped);
        if (mapped.length === 0) setErr("飞牛暂未搜到该语言字幕，可切换语言或使用全网搜索");
      } catch (e) {
        if (alive.current && searchSeqRef.current === seq) {
          setItems([]);
          setErr(String(e));
        }
      } finally {
        if (alive.current && searchSeqRef.current === seq) setLoading(false);
      }
    },
    [mediaGuid],
  );

  const searchWeb = useCallback(async (q: string) => {
    const term = q.trim();
    if (!term) return;
    const seq = ++searchSeqRef.current;
    setLoading(true);
    setErr("");
    setNotice("");
    try {
      const r = await invoke<{ items: SubItem[] }>("subtitle_search", { query: term });
      if (!alive.current || searchSeqRef.current !== seq) return;
      const list = Array.isArray(r?.items) ? r.items : [];
      setItems(list);
      if (list.length === 0) setErr("没有搜到字幕，换个关键词再试");
    } catch (e) {
      if (alive.current && searchSeqRef.current === seq) {
        setItems([]);
        setErr(String(e));
      }
    } finally {
      if (alive.current && searchSeqRef.current === seq) setLoading(false);
    }
  }, []);

  useEffect(() => {
    alive.current = true;
    return () => {
      alive.current = false;
    };
  }, []);

  useEffect(() => {
    if (tab === "fnos" && hasFnos) {
      void searchFnos(lan);
    } else if (tab === "web" && query.trim()) {
      void searchWeb(query);
    }
    // 仅在切 tab / 切语言 / 初始打开时自动触发；输入关键词时由回车或按钮触发
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [tab, lan, hasFnos]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") {
        e.stopPropagation();
        onClose();
      }
    };
    window.addEventListener("keydown", onKey, true);
    return () => window.removeEventListener("keydown", onKey, true);
  }, [onClose]);

  const download = async (it: SubItem) => {
    if (downloading) return;
    setDownloading(it.id);
    setErr("");
    setNotice("");
    try {
      if (it.kind === "fnos" && mediaGuid?.trim()) {
        const r = await invoke<any>("fnos_subtitle_download", {
          mediaGuid: mediaGuid.trim(),
          trimId: it.id,
        });
        if (!alive.current) return;
        const d = r?.data ?? r ?? {};
        const guid = String(d?.guid ?? "").trim();
        const title = String(d?.title ?? d?.file_name ?? it.title).trim();
        const format = String(d?.format ?? "").trim();
        const language = String(d?.language ?? lan).trim();
        if (guid && onNasSubtitleDownloaded) {
          onNasSubtitleDownloaded({ guid, title, format, language });
          onClose();
          return;
        }
        setNotice(`已下载到飞牛媒体库：${title}`);
        return;
      }

      const r = await invoke<DownloadResp>("subtitle_download", {
        kind: it.kind,
        id: it.id,
        filename: it.title,
      });
      if (!alive.current) return;
      if (r?.data && onSubtitleBytesDownloaded) {
        onSubtitleBytesDownloaded({ title: r.title ?? it.title, dataBase64: r.data });
        onClose();
        return;
      }
      if (r?.mounted) {
        setNotice(`已下载并挂载：${r.title ?? it.title}`);
      } else {
        setNotice(`已下载字幕：${r.title ?? it.title}`);
      }
    } catch (e) {
      if (alive.current) setErr(String(e));
    } finally {
      if (alive.current) setDownloading("");
    }
  };

  return createPortal(
    <div className="meta-mask" onClick={onClose}>
      <div className="meta-modal sp-modal" onClick={(e) => e.stopPropagation()}>
        <div className="meta-h">
          <h3>
            <IcoCaptionsL size={15} strokeWidth={2} /> 字幕搜索
          </h3>
          <span className="meta-sub" title={defaultQuery}>
            {defaultQuery}
          </span>
          <button className="meta-x" onClick={onClose} title="关闭（Esc）">
            <IcoXL size={15} strokeWidth={1.8} />
          </button>
        </div>

        <div className="meta-b">
          {hasFnos && (
            <div className="meta-row" style={{ gap: 8, marginBottom: 8 }}>
              <button
                type="button"
                className={`meta-btn${tab === "fnos" ? " is-active" : ""}`}
                style={tab === "fnos" ? { background: "var(--accent-solid)", color: "#fff", borderColor: "transparent" } : undefined}
                onClick={() => setTab("fnos")}
              >
                飞牛字幕
              </button>
              <button
                type="button"
                className={`meta-btn${tab === "web" ? " is-active" : ""}`}
                style={tab === "web" ? { background: "var(--accent-solid)", color: "#fff", borderColor: "transparent" } : undefined}
                onClick={() => setTab("web")}
              >
                全网搜索
              </button>
            </div>
          )}

          {tab === "fnos" && hasFnos ? (
            <div className="meta-row" style={{ gap: 6, flexWrap: "wrap" }}>
              {FNOS_LANGS.map((opt) => (
                <button
                  key={opt.code}
                  type="button"
                  className="meta-btn"
                  style={lan === opt.code ? { background: "var(--sel-bg-strong)", borderColor: "var(--accent)" } : undefined}
                  disabled={loading}
                  onClick={() => setLan(opt.code)}
                >
                  {opt.label}
                </button>
              ))}
              <button
                type="button"
                className="meta-btn"
                style={{ marginLeft: "auto" }}
                disabled={loading}
                onClick={() => void searchFnos(lan)}
              >
                <IcoSearchL size={13} strokeWidth={2} /> {loading ? "搜索中…" : "重新搜索"}
              </button>
            </div>
          ) : (
            <div className="meta-row mp-search">
              <input
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && !loading && void searchWeb(query)}
                placeholder="输入剧名 / 电影名"
                autoFocus
              />
              <button className="meta-btn" disabled={loading || !query.trim()} onClick={() => void searchWeb(query)}>
                <IcoSearchL size={13} strokeWidth={2} /> {loading ? "搜索中…" : "搜索"}
              </button>
            </div>
          )}

          {err && <p className="meta-err">{err}</p>}
          {notice && <p className="meta-dim">{notice}</p>}

          {loading ? (
            <p className="meta-dim">正在搜索…</p>
          ) : (
            <div className="sp-list">
              {items.map((it) => (
                <div className="sp-item" key={`${it.kind}:${it.id}`}>
                  <div className="sp-info">
                    <div className="sp-name" title={it.title}>
                      {it.title}
                    </div>
                    <div className="sp-subline">
                      <span className={`sp-badge sp-${it.kind}`}>{KIND_LABEL[it.kind] ?? it.kind}</span>
                      {it.hint && <span className="sp-hint">{it.hint}</span>}
                    </div>
                  </div>
                  <button
                    className="meta-btn sp-use-btn"
                    disabled={!!downloading}
                    onClick={() => void download(it)}
                  >
                    <IcoDlL size={12} strokeWidth={2} />
                    {downloading === it.id ? "下载中…" : onNasSubtitleDownloaded || onSubtitleBytesDownloaded ? "使用" : "下载"}
                  </button>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </div>,
    portalContainer ?? document.body,
  );
}
