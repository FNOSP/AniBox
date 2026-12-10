import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { RefreshCw as IcoRefresh, Trash2 as IcoTrash } from "lucide-react";
import { ALLOW_ADULT_MODULES } from "../../../lib/storeEdition";
import {
  ADULT_SOURCES_PHRASE,
  adultSourcesEnabled,
  isAdultSource,
  onAdultSourcesChange,
  setAdultSourcesEnabled,
} from "../../../lib/adultSources";

type DjSource = {
  id: string;
  name: string;
  available?: boolean;
  adult?: boolean;
};

type SrcHealth = Record<string, { fail: number; at: number }>;

const SRC_CACHE_KEY = "anibox-dj-sources-v1";
const SRC_HEALTH_KEY = "anibox-dj-src-health-v1";

const FALLBACK_SOURCES: DjSource[] = [
  { id: "hongguo", name: "红果", adult: false },
  { id: "jinguo", name: "剧果", adult: true },
  { id: "jinguoduanju", name: "禁果短剧", adult: true },
  { id: "yeguo", name: "野果", adult: true },
  { id: "heitao", name: "黑桃", adult: true },
  { id: "huangdou", name: "黄豆", adult: true },
];

function readHealth(): SrcHealth {
  try {
    const v = JSON.parse(localStorage.getItem(SRC_HEALTH_KEY) || "{}");
    return v && typeof v === "object" ? (v as SrcHealth) : {};
  } catch {
    return {};
  }
}

function readCachedSources(): DjSource[] {
  try {
    const v = JSON.parse(localStorage.getItem(SRC_CACHE_KEY) || "null");
    return Array.isArray(v) && v.length ? (v as DjSource[]) : FALLBACK_SOURCES;
  } catch {
    return FALLBACK_SOURCES;
  }
}

export function DuanjuSourcesSection() {
  const [sources, setSources] = useState<DjSource[]>(readCachedSources);
  const [health, setHealth] = useState<SrcHealth>(readHealth);
  const [probing, setProbing] = useState(false);
  const [adultOn, setAdultOn] = useState(adultSourcesEnabled);
  const [adultAsk, setAdultAsk] = useState(false);
  const [adultText, setAdultText] = useState("");
  const [account, setAccount] = useState<{ loggedIn: boolean; name: string } | null>(null);
  const [histCount, setHistCount] = useState<number | null>(null);
  const [confirmClear, setConfirmClear] = useState(false);
  const [note, setNote] = useState<{ tone: "ok" | "err" | "dim"; text: string } | null>(null);

  useEffect(() => onAdultSourcesChange(() => setAdultOn(adultSourcesEnabled())), []);

  const loadAll = useCallback(async () => {
    try {
      const init = await invoke<{ sources?: DjSource[] | null }>("duanju_init");
      if (Array.isArray(init?.sources) && init.sources.length) {
        const list = init.sources.filter((s) => s && typeof s.id === "string");
        setSources(list);
        try {
          localStorage.setItem(SRC_CACHE_KEY, JSON.stringify(list));
        } catch {
          /* 忽略存储异常 */
        }
      }
    } catch {
      /* 核心未就绪时保留缓存清单 */
    }
    try {
      const acc = await invoke<{ loggedIn?: boolean; name?: string }>("duanju_account_status");
      setAccount({ loggedIn: !!acc?.loggedIn, name: acc?.name ?? "" });
    } catch {
      setAccount({ loggedIn: false, name: "" });
    }
    try {
      const hist = await invoke<Record<string, unknown>>("duanju_history");
      setHistCount(hist && typeof hist === "object" ? Object.keys(hist).length : 0);
    } catch {
      setHistCount(0);
    }
  }, []);

  useEffect(() => {
    void loadAll();
  }, [loadAll]);

  const visibleSources = sources.filter(
    (s) => adultOn || !(s.adult ?? isAdultSource(s.id)),
  );

  const probeAll = async () => {
    if (probing || visibleSources.length === 0) return;
    setProbing(true);
    setNote(null);
    const next: SrcHealth = { ...health };
    let ok = 0;
    let fail = 0;
    await Promise.all(
      visibleSources.map(async (s) => {
        if (s.available === false) {
          next[s.id] = { fail: 1, at: Date.now() };
          fail++;
          return;
        }
        try {
          await invoke("duanju_catalog", {
            source: s.id,
            category: "",
            page: 1,
            pageSize: 6,
          });
          next[s.id] = { fail: 0, at: Date.now() };
          ok++;
        } catch {
          next[s.id] = { fail: (next[s.id]?.fail ?? 0) + 1, at: Date.now() };
          fail++;
        }
      }),
    );
    setHealth(next);
    try {
      localStorage.setItem(SRC_HEALTH_KEY, JSON.stringify(next));
    } catch {
      /* 忽略 */
    }
    window.dispatchEvent(new Event("anibox:duanju-changed"));
    setNote({ tone: fail === 0 ? "ok" : "dim", text: `探测完成：${ok} 个可用，${fail} 个异常` });
    setProbing(false);
  };

  const enableAdult = () => {
    if (adultText.trim() !== ADULT_SOURCES_PHRASE) return;
    setAdultSourcesEnabled(true);
    setAdultOn(true);
    setAdultAsk(false);
    setAdultText("");
    window.dispatchEvent(new Event("anibox:duanju-changed"));
  };

  const logoutAccount = async () => {
    try {
      await invoke("duanju_logout");
      setAccount({ loggedIn: false, name: "" });
      setNote({ tone: "ok", text: "已退出短剧账号" });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    }
  };

  const clearHistory = async () => {
    setConfirmClear(false);
    try {
      await invoke("duanju_history_clear");
      setHistCount(0);
      setNote({ tone: "ok", text: "已清空短剧观看记录" });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    }
  };

  return (
    <div className="src-stack">
      <div className="src-bar">
        <span className="src-list-count">可见站源 {visibleSources.length} 个</span>
        <div className="src-tools">
          <button
            type="button"
            className="set-btn"
            disabled={probing || visibleSources.length === 0}
            onClick={() => void probeAll()}
          >
            <IcoRefresh size={13} strokeWidth={2} />
            {probing ? "探测中…" : "探测可用性"}
          </button>
        </div>
      </div>

      {/* 站源状态列表 */}
      <div className="set-group">
        <div className="src-list">
          {visibleSources.map((s) => {
            const adult = s.adult ?? isAdultSource(s.id);
            const h = health[s.id];
            const bad = s.available === false || (h && h.fail > 0);
            const good = s.available !== false && h && h.fail === 0;
            return (
              <div key={s.id} className="src-item">
                <span className={`src-dot ${bad ? "err" : good ? "ok" : "dim"}`} />
                <span className="src-item-name">{s.name}</span>
                <span className="src-badge dim">{s.id}</span>
                {adult && <span className="src-badge warn">18+</span>}
                <span className="src-spacer" />
                <span className={`src-badge ${bad ? "err" : good ? "ok" : "dim"}`}>
                  {s.available === false
                    ? "模块不可用"
                    : h
                      ? h.fail > 0
                        ? "连接异常"
                        : "正常"
                      : "未探测"}
                </span>
              </div>
            );
          })}
        </div>
      </div>

      {/* 站源权限、账号与观看记录 */}
      <div className="set-group">
        {ALLOW_ADULT_MODULES && (
          <div className="set-row">
            <div>
              <span className="set-k">短剧 18+ 站源</span>
              <div className="set-desc">默认仅显示红果，开启需年满 18 周岁并手动确认</div>
            </div>
            <button
              type="button"
              className={`set-sw${adultOn ? " on" : ""}`}
              aria-pressed={adultOn}
              aria-label="短剧 18+ 站源"
              onClick={() => {
                if (adultOn) {
                  setAdultSourcesEnabled(false);
                  setAdultOn(false);
                  window.dispatchEvent(new Event("anibox:duanju-changed"));
                  return;
                }
                setAdultText("");
                setAdultAsk(true);
              }}
            />
          </div>
        )}

        <div className="set-row">
          <div>
            <span className="set-k">短剧账号</span>
            <div className="set-desc">
              {account === null
                ? "读取中…"
                : account.loggedIn
                  ? `已登录 ${account.name || ""}`
                  : "未登录"}
            </div>
          </div>
          {account?.loggedIn && (
            <button type="button" className="set-btn danger" onClick={() => void logoutAccount()}>
              退出登录
            </button>
          )}
        </div>

        <div className="set-row">
          <div>
            <span className="set-k">观看记录</span>
            <div className="set-desc">
              {histCount === null ? "读取中…" : `已保存 ${histCount} 条短剧进度`}
            </div>
          </div>
          {confirmClear ? (
            <div className="src-del-confirm">
              <button type="button" className="set-btn danger" onClick={() => void clearHistory()}>
                确认清空
              </button>
              <button type="button" className="set-btn" onClick={() => setConfirmClear(false)}>
                取消
              </button>
            </div>
          ) : (
            <button
              type="button"
              className="set-btn"
              disabled={!histCount}
              onClick={() => setConfirmClear(true)}
            >
              <IcoTrash size={13} strokeWidth={1.8} />
              清空记录
            </button>
          )}
        </div>
      </div>

      {note && <div className={`src-alert ${note.tone}`}>{note.text}</div>}

      {/* 18+ 二次安全确认门禁 */}
      {ALLOW_ADULT_MODULES && adultAsk && (
        <div className="close-ask" onClick={() => setAdultAsk(false)}>
          <div className="close-ask-box" onClick={(e) => e.stopPropagation()}>
            <h3>开启短剧 18+ 站源</h3>
            <p>
              开启后站源列表会出现含成人内容的站点，仅限年满 18 周岁的用户访问。请在下方输入{" "}
              <b>{ADULT_SOURCES_PHRASE}</b> 以确认。
            </p>
            <input
              className="close-ask-in"
              value={adultText}
              autoFocus
              placeholder={ADULT_SOURCES_PHRASE}
              aria-label={`输入 ${ADULT_SOURCES_PHRASE} 以开启`}
              onChange={(e) => setAdultText(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Enter") enableAdult();
              }}
            />
            <div className="close-ask-acts">
              <button type="button" className="set-btn" onClick={() => setAdultAsk(false)}>
                取消
              </button>
              <button
                type="button"
                className="set-btn danger"
                disabled={adultText.trim() !== ADULT_SOURCES_PHRASE}
                onClick={enableAdult}
              >
                确认开启
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
