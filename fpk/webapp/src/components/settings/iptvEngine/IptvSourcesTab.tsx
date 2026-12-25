// components/settings/iptvEngine/IptvSourcesTab.tsx —— 订阅源管理、单源测活与推荐公开源/本地 Docker 模板导入。
import { useState } from "react";
import {
  ChevronDown as IcoChevronDown,
  ChevronUp as IcoChevronUp,
  Plus as IcoPlus,
  Sparkles as IcoSparkles,
  Trash2 as IcoTrash,
  Wifi as IcoWifi,
} from "@/components/icons";
import { formatIptvTime, testIptvSource } from "../../../lib/iptvEngine/api";
import type {
  IptvEngineConfig,
  IptvPresetTemplate,
  IptvSourceItem,
  IptvSourceTestResult,
} from "../../../lib/iptvEngine/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsSwitch } from "../SettingsControls";

const CATEGORY_LABEL: Record<string, string> = {
  china: "国内精选",
  radio: "FM 电台",
  global: "全球公开",
  docker: "本地 Docker",
};

export function IptvSourcesTab({
  canEdit,
  config,
  presets,
  saving,
  onSaveConfig,
}: {
  canEdit: boolean;
  config: IptvEngineConfig;
  presets: IptvPresetTemplate[];
  saving: boolean;
  onSaveConfig: (next: IptvEngineConfig, toastText: string) => Promise<void>;
}) {
  const [newName, setNewName] = useState("");
  const [newUrl, setNewUrl] = useState("");
  const [newKind, setNewKind] = useState<"tv" | "radio" | "mixed">("tv");
  const [newUseProxy, setNewUseProxy] = useState(false);
  const [newUa, setNewUa] = useState("");
  const [newReferer, setNewReferer] = useState("");

  const [expandedId, setExpandedId] = useState<string>("");
  const [testingId, setTestingId] = useState<string>("");
  const [testMap, setTestMap] = useState<Record<string, IptvSourceTestResult>>({});
  const [showPresets, setShowPresets] = useState<boolean>(config.sources.length <= 2);

  const persistSources = async (sources: IptvSourceItem[], msg: string) => {
    const normalized = sources.map((s, idx) => ({ ...s, priority: (idx + 1) * 10 }));
    await onSaveConfig({ ...config, sources: normalized }, msg);
  };

  const handleToggleSource = async (id: string, enabled: boolean) => {
    if (!canEdit || saving) return;
    const next = config.sources.map((s) => (s.id === id ? { ...s, enabled } : s));
    await persistSources(next, enabled ? "已启用该订阅源" : "已停用该订阅源");
  };

  const handleMove = async (idx: number, dir: -1 | 1) => {
    if (!canEdit || saving) return;
    const target = idx + dir;
    if (target < 0 || target >= config.sources.length) return;
    const next = [...config.sources];
    const [moved] = next.splice(idx, 1);
    next.splice(target, 0, moved);
    await persistSources(next, "已调整订阅源优先级");
  };

  const handleDelete = async (id: string) => {
    if (!canEdit || saving) return;
    const next = config.sources.filter((s) => s.id !== id);
    await persistSources(next, "已删除订阅源");
  };

  const handleUpdateSourceField = async (id: string, patch: Partial<IptvSourceItem>) => {
    if (!canEdit || saving) return;
    const next = config.sources.map((s) => (s.id === id ? { ...s, ...patch } : s));
    await persistSources(next, "已保存订阅源设置");
  };

  const handleTestOne = async (src: IptvSourceItem) => {
    if (testingId) return;
    setTestingId(src.id);
    try {
      const res = await testIptvSource(src);
      setTestMap((prev) => ({ ...prev, [src.id]: res }));
    } catch (e) {
      setTestMap((prev) => ({
        ...prev,
        [src.id]: { ok: false, error: e instanceof Error ? e.message : String(e) },
      }));
    } finally {
      setTestingId("");
    }
  };

  const handleAddCustom = async () => {
    if (!canEdit || saving) return;
    const url = newUrl.trim();
    if (!url) {
      showAppToast("请填写订阅源地址");
      return;
    }
    if (config.sources.some((s) => s.url.trim() === url)) {
      showAppToast("该订阅源地址已存在");
      return;
    }
    const item: IptvSourceItem = {
      id: `src_${Date.now().toString(36)}`,
      name: newName.trim() || "自定义直播源",
      url,
      enabled: true,
      format: "auto",
      ipType: "all",
      kind: newKind,
      useProxy: newUseProxy,
      userAgent: newUa.trim(),
      referer: newReferer.trim(),
      priority: (config.sources.length + 1) * 10,
    };
    await persistSources([...config.sources, item], "已添加订阅源");
    setNewName("");
    setNewUrl("");
    setNewUa("");
    setNewReferer("");
    setNewUseProxy(false);
  };

  const handleImportPreset = async (preset: IptvPresetTemplate) => {
    if (!canEdit || saving) return;
    if (config.sources.some((s) => s.url === preset.url || (preset.key && s.builtinKey === preset.key))) {
      showAppToast("该推荐源已在列表中");
      return;
    }
    const item: IptvSourceItem = {
      id: `src_${preset.key}_${Date.now().toString(36).slice(-4)}`,
      name: preset.name,
      url: preset.url,
      enabled: true,
      format: preset.format,
      ipType: preset.ipType,
      kind: preset.kind,
      useProxy: preset.useProxy,
      priority: (config.sources.length + 1) * 10,
      builtinKey: preset.key,
    };
    await persistSources([...config.sources, item], `已导入「${preset.name}」`);
  };

  const hasPreset = (p: IptvPresetTemplate) =>
    config.sources.some((s) => s.url === p.url || (p.key && s.builtinKey === p.key));

  return (
    <div className="dme-tab-pane">
      {/* ── 已配置订阅源列表 ── */}
      <SettingsGroup
        title={`订阅源列表（${config.sources.length} 条）`}
        action={
          <button
            type="button"
            className="spg-btn"
            onClick={() => setShowPresets((v) => !v)}
          >
            <IcoSparkles size={13} />
            <span>{showPresets ? "收起推荐模板" : "推荐源与 Docker 模板"}</span>
          </button>
        }
      >
        {config.sources.length === 0 ? (
          <div className="spg-row is-block">
            <span className="spg-val-muted">
              当前没有订阅源，可在下方导入推荐公开源或填入自定义 M3U / TXT / 本地 Docker 源地址
            </span>
          </div>
        ) : (
          <div className="iptv-src-list">
            {config.sources.map((src, idx) => {
              const expanded = expandedId === src.id;
              const tested = testMap[src.id];
              return (
                <div key={src.id} className={`iptv-src-item${src.enabled ? "" : " is-disabled"}`}>
                  <div className="iptv-src-top">
                    <div className="iptv-src-main">
                      <div className="iptv-src-title-row">
                        <span className="iptv-src-name">{src.name}</span>
                        <span className="iptv-tag">
                          {src.kind === "radio" ? "FM 广播" : src.kind === "mixed" ? "综合" : "电视"}
                        </span>
                        {src.useProxy && <span className="iptv-tag is-accent">走代理</span>}
                        {src.lastStatus === "ok" && (
                          <span className="iptv-tag is-ok">
                            {src.lastCount ?? 0} 台 {src.lastLatencyMs ? `${src.lastLatencyMs}ms` : ""}
                          </span>
                        )}
                        {src.lastStatus === "error" && (
                          <span className="iptv-tag is-err" title={src.lastError}>
                            抓取失败
                          </span>
                        )}
                        {src.lastFetchAt ? (
                          <span className="iptv-tag">{formatIptvTime(src.lastFetchAt)}</span>
                        ) : null}
                      </div>
                      <div className="iptv-src-url">{src.url}</div>
                      {src.lastStatus === "error" && src.lastError && (
                        <div className="iptv-preset-desc" style={{ color: "var(--bad, #ff453a)" }}>
                          {src.lastError}
                        </div>
                      )}
                    </div>

                    <div className="iptv-src-actions">
                      <SettingsSwitch
                        ariaLabel={`启用 ${src.name}`}
                        checked={src.enabled}
                        disabled={!canEdit || saving}
                        onChange={(v) => void handleToggleSource(src.id, v)}
                      />
                      <button
                        type="button"
                        className="spg-btn"
                        disabled={testingId === src.id}
                        onClick={() => void handleTestOne(src)}
                      >
                        <IcoWifi size={13} />
                        <span>{testingId === src.id ? "检测中…" : "测试"}</span>
                      </button>
                      {canEdit && (
                        <>
                          <button
                            type="button"
                            className="spg-btn"
                            title="上移优先级"
                            disabled={idx === 0 || saving}
                            onClick={() => void handleMove(idx, -1)}
                          >
                            <IcoChevronUp size={13} />
                          </button>
                          <button
                            type="button"
                            className="spg-btn"
                            title="下移优先级"
                            disabled={idx === config.sources.length - 1 || saving}
                            onClick={() => void handleMove(idx, 1)}
                          >
                            <IcoChevronDown size={13} />
                          </button>
                          <button
                            type="button"
                            className="spg-btn"
                            onClick={() => setExpandedId(expanded ? "" : src.id)}
                          >
                            <span>{expanded ? "收起" : "编辑"}</span>
                          </button>
                          <button
                            type="button"
                            className="spg-btn"
                            title="删除订阅源"
                            disabled={saving}
                            onClick={() => void handleDelete(src.id)}
                          >
                            <IcoTrash size={13} />
                          </button>
                        </>
                      )}
                    </div>
                  </div>

                  {tested && (
                    <div className={`iptv-test-banner ${tested.ok ? "is-ok" : "is-err"}`}>
                      {tested.ok ? (
                        <span>
                          可用（{tested.format?.toUpperCase()} / {tested.latencyMs}ms）：
                          {tested.groups} 分组 / {tested.channels} 频道（IPv4 {tested.ipv4Lines} 条，IPv6{" "}
                          {tested.ipv6Lines} 条{tested.radioCount ? `，电台 ${tested.radioCount} 个` : ""}）
                        </span>
                      ) : (
                        <span>测试失败：{tested.error}</span>
                      )}
                    </div>
                  )}

                  {expanded && canEdit && (
                    <SourceInlineEditor
                      source={src}
                      saving={saving}
                      onSave={(patch) => void handleUpdateSourceField(src.id, patch)}
                    />
                  )}
                </div>
              );
            })}
          </div>
        )}
      </SettingsGroup>

      {/* ── 一键导入推荐源与本地 Docker 模板 ── */}
      {showPresets && presets.length > 0 && (
        <SettingsGroup title="推荐公开源与本地 Docker 模板">
          <div className="iptv-preset-grid">
            {presets.map((p) => {
              const exists = hasPreset(p);
              return (
                <div key={p.key} className="iptv-preset-card">
                  <div>
                    <div className="iptv-src-title-row" style={{ marginBottom: 4 }}>
                      <span className="iptv-preset-name">{p.name}</span>
                      <span className="iptv-tag">{CATEGORY_LABEL[p.category] || p.category}</span>
                    </div>
                    <div className="iptv-preset-desc">{p.description}</div>
                  </div>
                  <div className="iptv-preset-foot">
                    <span className="iptv-tag">{p.ipType.toUpperCase()}</span>
                    <button
                      type="button"
                      className={`spg-btn${exists ? "" : " is-primary"}`}
                      disabled={!canEdit || saving || exists}
                      onClick={() => void handleImportPreset(p)}
                    >
                      <IcoPlus size={13} />
                      <span>{exists ? "已添加" : "一键导入"}</span>
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        </SettingsGroup>
      )}

      {/* ── 添加自定义订阅源 ── */}
      {canEdit && (
        <SettingsGroup title="添加自定义订阅源">
          <div className="spg-row is-block">
            <div className="dme-form-grid">
              <div className="dme-form-cell">
                <label className="dme-form-label">源名称</label>
                <input
                  className="spg-input"
                  placeholder="如：本地 uhdiptv / 家庭组播源"
                  value={newName}
                  onChange={(e) => setNewName(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">内容类型</label>
                <select
                  className="spg-input"
                  value={newKind}
                  onChange={(e) => setNewKind(e.target.value as "tv" | "radio" | "mixed")}
                >
                  <option value="tv">电视频道</option>
                  <option value="radio">FM 广播电台</option>
                  <option value="mixed">电视与电台混合</option>
                </select>
              </div>
              <div className="dme-form-cell" style={{ gridColumn: "1 / -1" }}>
                <label className="dme-form-label">订阅地址（支持 M3U / M3U8 / TVBox TXT / JSON）</label>
                <input
                  className="spg-input"
                  placeholder="https://example.com/iptv.m3u 或 http://127.0.0.1:38766/4kfifa.m3u"
                  value={newUrl}
                  onChange={(e) => setNewUrl(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">自定义 User-Agent（可选）</label>
                <input
                  className="spg-input"
                  placeholder="留空默认 AniBox/1.0，403 时自动重试空壳 UA"
                  value={newUa}
                  onChange={(e) => setNewUa(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">自定义 Referer（可选）</label>
                <input
                  className="spg-input"
                  placeholder="可选，防盗链源填写来源页"
                  value={newReferer}
                  onChange={(e) => setNewReferer(e.target.value)}
                />
              </div>
            </div>
            <div className="dme-toolbar" style={{ marginTop: 12 }}>
              <label className="spg-inline-group" style={{ cursor: "pointer", fontSize: 13 }}>
                <SettingsSwitch
                  ariaLabel="通过网络代理拉取该源"
                  checked={newUseProxy}
                  onChange={setNewUseProxy}
                />
                <span>通过网络代理拉取（GitHub 或海外源建议开启）</span>
              </label>
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={saving || !newUrl.trim()}
                onClick={() => void handleAddCustom()}
              >
                <IcoPlus size={13} />
                <span>添加订阅源</span>
              </button>
            </div>
          </div>
        </SettingsGroup>
      )}
    </div>
  );
}

function SourceInlineEditor({
  source,
  saving,
  onSave,
}: {
  source: IptvSourceItem;
  saving: boolean;
  onSave: (patch: Partial<IptvSourceItem>) => void;
}) {
  const [name, setName] = useState(source.name);
  const [url, setUrl] = useState(source.url);
  const [kind, setKind] = useState<"tv" | "radio" | "mixed">(source.kind || "tv");
  const [format, setFormat] = useState<"auto" | "m3u" | "txt" | "json">(source.format || "auto");
  const [ua, setUa] = useState(source.userAgent || "");
  const [referer, setReferer] = useState(source.referer || "");
  const [groupPrefix, setGroupPrefix] = useState(source.groupPrefix || "");
  const [useProxy, setUseProxy] = useState(!!source.useProxy);

  return (
    <div className="iptv-src-adv">
      <div className="dme-form-grid">
        <div className="dme-form-cell">
          <label className="dme-form-label">名称</label>
          <input className="spg-input" value={name} onChange={(e) => setName(e.target.value)} />
        </div>
        <div className="dme-form-cell">
          <label className="dme-form-label">格式</label>
          <select
            className="spg-input"
            value={format}
            onChange={(e) => setFormat(e.target.value as "auto" | "m3u" | "txt" | "json")}
          >
            <option value="auto">自动识别</option>
            <option value="m3u">M3U / M3U8</option>
            <option value="txt">TVBox TXT</option>
            <option value="json">JSON</option>
          </select>
        </div>
        <div className="dme-form-cell" style={{ gridColumn: "1 / -1" }}>
          <label className="dme-form-label">订阅地址</label>
          <input className="spg-input" value={url} onChange={(e) => setUrl(e.target.value)} />
        </div>
        <div className="dme-form-cell">
          <label className="dme-form-label">类型</label>
          <select
            className="spg-input"
            value={kind}
            onChange={(e) => setKind(e.target.value as "tv" | "radio" | "mixed")}
          >
            <option value="tv">电视频道</option>
            <option value="radio">FM 广播电台</option>
            <option value="mixed">综合</option>
          </select>
        </div>
        <div className="dme-form-cell">
          <label className="dme-form-label">分组前缀（可选）</label>
          <input
            className="spg-input"
            placeholder="例如：4K-"
            value={groupPrefix}
            onChange={(e) => setGroupPrefix(e.target.value)}
          />
        </div>
        <div className="dme-form-cell">
          <label className="dme-form-label">User-Agent</label>
          <input className="spg-input" value={ua} onChange={(e) => setUa(e.target.value)} />
        </div>
        <div className="dme-form-cell">
          <label className="dme-form-label">Referer</label>
          <input className="spg-input" value={referer} onChange={(e) => setReferer(e.target.value)} />
        </div>
      </div>
      <div className="dme-toolbar">
        <label className="spg-inline-group" style={{ cursor: "pointer", fontSize: 13 }}>
          <SettingsSwitch ariaLabel="该源走网络代理" checked={useProxy} onChange={setUseProxy} />
          <span>通过网络代理拉取</span>
        </label>
        <button
          type="button"
          className="spg-btn is-primary"
          disabled={saving || !url.trim()}
          onClick={() =>
            onSave({
              name: name.trim() || source.name,
              url: url.trim(),
              kind,
              format,
              userAgent: ua.trim(),
              referer: referer.trim(),
              groupPrefix: groupPrefix.trim(),
              useProxy,
            })
          }
        >
          <span>保存此源</span>
        </button>
      </div>
    </div>
  );
}
