// components/settings/BuiltinDanmuConfigPanel.tsx —— 内置 danmu_api 简化配置面板。
// 在 AniBox 设置页内直接管理高频配置（平台源勾选、繁转简、限流、令牌、合并规则、Cookie），
// 持久化至 $TRIM_PKGVAR/danmu_api.env 并热生效，同时提供直达原生控制台的进阶入口。
import { useCallback, useEffect, useState } from "react";
import { Check as IcoCheck, ExternalLink as IcoExt } from "@/components/icons";
import {
  fetchBuiltinDanmuConfig,
  saveBuiltinDanmuConfig,
  type BuiltinDanmuConfigInfo,
} from "../../lib/nasServicesApi";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "./SettingsControls";

const SOURCE_CATALOG: { id: string; label: string }[] = [
  { id: "tencent", label: "腾讯视频" },
  { id: "youku", label: "优酷" },
  { id: "iqiyi", label: "爱奇艺" },
  { id: "imgo", label: "芒果TV" },
  { id: "bilibili", label: "B站" },
  { id: "migu", label: "咪咕" },
  { id: "renren", label: "人人视频" },
  { id: "hanjutv", label: "韩剧TV" },
  { id: "douban", label: "豆瓣" },
  { id: "360", label: "360" },
  { id: "sohu", label: "搜狐" },
  { id: "leshi", label: "乐视" },
  { id: "xigua", label: "西瓜" },
  { id: "bahamut", label: "巴哈姆特" },
  { id: "dandan", label: "弹弹play" },
  { id: "animeko", label: "Animeko" },
];

const DEFAULT_MAIN_SOURCES = [
  "douban",
  "360",
  "tencent",
  "youku",
  "iqiyi",
  "imgo",
  "bilibili",
  "migu",
  "renren",
  "hanjutv",
];

export function BuiltinDanmuConfigPanel({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  const [cfg, setCfg] = useState<BuiltinDanmuConfigInfo | null>(null);
  const [sources, setSources] = useState<string[]>(DEFAULT_MAIN_SOURCES);
  const [token, setToken] = useState("87654321");
  const [rateLimit, setRateLimit] = useState(0);
  const [mergePairs, setMergePairs] = useState("");
  const [simplified, setSimplified] = useState(true);
  const [showCookies, setShowCookies] = useState(false);
  const [biliCookie, setBiliCookie] = useState("");
  const [doubanCookie, setDoubanCookie] = useState("");
  const [saving, setSaving] = useState(false);

  const load = useCallback(async () => {
    try {
      const c = await fetchBuiltinDanmuConfig();
      setCfg(c);
      setSources(c.sources);
      setToken(c.token || "87654321");
      setRateLimit(c.rateLimit ?? 0);
      setMergePairs(c.mergeSourcePairs || "");
      setSimplified(!!c.animeTitleSimplified);
    } catch {
      /* ignore */
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load, refreshSeq]);

  const toggleSource = (id: string) => {
    if (!canEditSources) return;
    setSources((prev) =>
      prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id],
    );
  };

  const handleSave = async () => {
    if (!canEditSources || saving) return;
    setSaving(true);
    try {
      const saved = await saveBuiltinDanmuConfig({
        sources,
        token: token.trim() || "87654321",
        rateLimit: Number.isFinite(rateLimit) && rateLimit >= 0 ? rateLimit : 0,
        mergeSourcePairs: mergePairs.trim(),
        animeTitleSimplified: simplified,
        ...(biliCookie.trim() ? { bilibiliCookie: biliCookie.trim() } : {}),
        ...(doubanCookie.trim() ? { doubanCookie: doubanCookie.trim() } : {}),
      });
      setCfg(saved);
      setBiliCookie("");
      setDoubanCookie("");
      showAppToast("内置弹幕配置已保存并热生效");
    } catch (e) {
      showAppToast(`保存失败：${String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const adminUrl = cfg?.adminToken
    ? `${window.location.origin}/danmu-api/${encodeURIComponent(cfg.adminToken)}`
    : `${window.location.origin}/danmu-api/`;

  return (
    <SettingsGroup
      title="弹幕源与引擎配置"
      action={
        <div style={{ display: "flex", gap: 8 }}>
          <a
            href={adminUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="spg-btn"
            style={{ textDecoration: "none" }}
          >
            <IcoExt size={14} />
            <span>原生后台</span>
          </a>
          {canEditSources && (
            <button
              type="button"
              className="spg-btn primary"
              disabled={saving}
              onClick={() => void handleSave()}
            >
              <IcoCheck size={14} />
              <span>{saving ? "保存中…" : "保存配置"}</span>
            </button>
          )}
        </div>
      }
    >
      <div style={{ padding: "12px 16px" }}>
        <div
          style={{
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            marginBottom: 10,
            fontSize: 13,
            fontWeight: 500,
          }}
        >
          <span>启用的平台源（已选 {sources.length} 个）</span>
          {canEditSources && (
            <div style={{ display: "flex", gap: 8 }}>
              <button
                type="button"
                className="spg-btn"
                onClick={() => setSources(SOURCE_CATALOG.map((s) => s.id))}
              >
                全选
              </button>
              <button
                type="button"
                className="spg-btn"
                onClick={() => setSources(DEFAULT_MAIN_SOURCES)}
              >
                推荐默认
              </button>
            </div>
          )}
        </div>
        <div
          style={{
            display: "flex",
            flexWrap: "wrap",
            gap: 8,
          }}
        >
          {SOURCE_CATALOG.map((src) => {
            const on = sources.includes(src.id);
            return (
              <button
                key={src.id}
                type="button"
                disabled={!canEditSources}
                onClick={() => toggleSource(src.id)}
                className={`spg-btn${on ? " primary" : ""}`}
                style={{
                  borderRadius: 999,
                  padding: "4px 12px",
                  fontSize: 12.5,
                  opacity: on ? 1 : 0.65,
                }}
              >
                {src.label}
              </button>
            );
          })}
        </div>
      </div>

      <SettingsRow
        label="繁体剧名自动转简体搜索"
        control={
          <SettingsSwitch
            checked={simplified}
            onChange={setSimplified}
            ariaLabel="繁体剧名自动转简体搜索"
            disabled={!canEditSources}
          />
        }
      />

      <SettingsRow
        label="API 访问令牌 (TOKEN)"
        control={
          <input
            type="text"
            className="spg-input"
            value={token}
            onChange={(e) => setToken(e.target.value)}
            disabled={!canEditSources}
            placeholder="87654321"
            style={{ width: 180 }}
          />
        }
      />

      <SettingsRow
        label="每分钟限流次数（0 为不限流）"
        control={
          <input
            type="number"
            min={0}
            max={600}
            className="spg-input"
            value={rateLimit}
            onChange={(e) => setRateLimit(Number(e.target.value) || 0)}
            disabled={!canEditSources}
            style={{ width: 100 }}
          />
        }
      />

      <SettingsRow
        label="多源合并规则"
        stack
        control={
          <input
            type="text"
            className="spg-input"
            value={mergePairs}
            onChange={(e) => setMergePairs(e.target.value)}
            disabled={!canEditSources}
            placeholder="如 dandan&bilibili,renren&hanjutv（留空不合并）"
            style={{ width: "100%", minWidth: 240 }}
          />
        }
      />

      <SettingsRow
        label="平台 Cookie（B站 / 豆瓣）"
        value={
          cfg
            ? `B站${cfg.bilibiliCookieSet ? "已填" : "未填"} / 豆瓣${cfg.doubanCookieSet ? "已填" : "未填"}`
            : undefined
        }
        control={
          <button
            type="button"
            className="spg-btn"
            onClick={() => setShowCookies((v) => !v)}
          >
            {showCookies ? "收起" : "配置"}
          </button>
        }
      />

      {showCookies && (
        <div
          style={{
            padding: "8px 16px 14px",
            display: "flex",
            flexDirection: "column",
            gap: 8,
          }}
        >
          <input
            type="password"
            className="spg-input"
            value={biliCookie}
            onChange={(e) => setBiliCookie(e.target.value)}
            disabled={!canEditSources}
            placeholder={
              cfg?.bilibiliCookieSet
                ? "B站 Cookie 已保存，留空保持不变"
                : "粘贴 B站 Cookie（可选）"
            }
          />
          <input
            type="password"
            className="spg-input"
            value={doubanCookie}
            onChange={(e) => setDoubanCookie(e.target.value)}
            disabled={!canEditSources}
            placeholder={
              cfg?.doubanCookieSet
                ? "豆瓣 Cookie 已保存，留空保持不变"
                : "粘贴豆瓣 Cookie（可选，降低风控）"
            }
          />
        </div>
      )}
    </SettingsGroup>
  );
}
