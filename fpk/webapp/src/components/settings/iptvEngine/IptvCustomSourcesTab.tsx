// components/settings/iptvEngine/IptvCustomSourcesTab.tsx —— 自定义订阅/直链源管理、一键导入社区推荐多源与本地 Docker（uhdiptv/Guovin）模板与失效测活。
import { useCallback, useEffect, useState } from "react";
import {
  Plus as IcoPlus,
  RefreshCw as IcoRefresh,
  Sparkles as IcoSparkles,
  Trash2 as IcoTrash,
  Wifi as IcoWifi,
  X as IcoStop,
} from "@/components/icons";
import {
  addIptvExternalSource,
  fetchIptvBuiltInSources,
  fetchIptvExternalSources,
  fetchIptvProbeStatus,
  postIptvExternalSourcesAction,
} from "../../../lib/builtinIptv/api";
import { COMMUNITY_IPTV_PRESETS } from "../../../lib/builtinIptv/presets";
import type {
  ExternalSourceEntry,
  IptvCommunityPreset,
  ProbeStatusResult,
} from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsSwitch } from "../SettingsControls";
import { useSourceEnableConfirm } from "../SourceDisclaimerModal";

const PRESET_CAT: Record<string, string> = {
  china: "国内精选",
  radio: "FM 电台",
  global: "全球公开",
  docker: "本地 Docker",
};

export function IptvCustomSourcesTab({
  canEdit,
  running,
  refreshTick,
}: {
  canEdit: boolean;
  running: boolean;
  refreshTick: number;
}) {
  const [sources, setSources] = useState<ExternalSourceEntry[]>([]);
  const [builtInCount, setBuiltInCount] = useState(0);
  const [loading, setLoading] = useState(false);
  const [busy, setBusy] = useState(false);
  const [showPresets, setShowPresets] = useState(true);
  const [probe, setProbe] = useState<ProbeStatusResult | null>(null);

  const [newName, setNewName] = useState("");
  const [newMode, setNewMode] = useState<"subscription" | "direct">("subscription");
  const [newUrl, setNewUrl] = useState("");
  const [newGroup, setNewGroup] = useState("");
  const [newUa, setNewUa] = useState("");
  const [newUseProxy, setNewUseProxy] = useState(false);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();

  const load = useCallback(async () => {
    if (!running) return;
    setLoading(true);
    try {
      const [ext, bi] = await Promise.all([
        fetchIptvExternalSources(),
        fetchIptvBuiltInSources().catch(() => ({ sources: [] })),
      ]);
      setSources(Array.isArray(ext.data?.sources) ? ext.data.sources : []);
      setBuiltInCount(bi.sources.length);
    } catch (e) {
      showAppToast(`读取外部源失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, [running]);

  useEffect(() => {
    void load();
  }, [load, refreshTick]);

  // 轮询失效探测进度
  useEffect(() => {
    if (!probe?.running) return;
    const id = window.setInterval(() => {
      void fetchIptvProbeStatus()
        .then((st) => setProbe(st))
        .catch(() => {});
    }, 1200);
    return () => window.clearInterval(id);
  }, [probe?.running]);

  const doToggle = async (idx: number, enabled: boolean) => {
    if (!canEdit || busy) return;
    setBusy(true);
    try {
      const next = sources.map((s, i) => (i === idx ? { ...s, enabled } : s));
      await postIptvExternalSourcesAction({
        action: "save",
        sources: { sources: next },
      });
      setSources(next);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      showAppToast(enabled ? "已启用外部源" : "已停用外部源");
    } catch (e) {
      showAppToast(`操作失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleToggle = (idx: number, enabled: boolean) => {
    if (!canEdit || busy) return;
    if (enabled) {
      const target = sources[idx];
      const name = target?.name?.trim() || "自定义外部直播源";
      askConfirmEnable(
        `外部直播源「${name}」`,
        () => doToggle(idx, true),
        "开启后将从该第三方外部地址拉取并解析直播频道。",
      );
      return;
    }
    void doToggle(idx, false);
  };

  const handleUpdateOne = async (idx: number) => {
    if (!canEdit || busy) return;
    setBusy(true);
    try {
      await postIptvExternalSourcesAction({ action: "update", index: idx });
      showAppToast("已完成该源拉取并更新播放列表");
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      await load();
    } catch (e) {
      showAppToast(`拉取失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleRemove = async (idx: number) => {
    if (!canEdit || busy) return;
    setBusy(true);
    try {
      await postIptvExternalSourcesAction({ action: "remove", index: idx });
      showAppToast("已删除外部源");
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      await load();
    } catch (e) {
      showAppToast(`删除失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleProbe = async (src: ExternalSourceEntry, idx: number) => {
    if (!canEdit) return;
    try {
      const res = (await postIptvExternalSourcesAction({
        action: "probeStart",
        id: src.id,
        index: idx,
      })) as ProbeStatusResult;
      setProbe({ ...res, running: true, sourceName: src.name });
      showAppToast(`已开始检测「${src.name}」线路可用性`);
    } catch (e) {
      showAppToast(`启动检测失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handleStopProbe = async () => {
    try {
      await postIptvExternalSourcesAction({ action: "probeCancel" });
      const st = await fetchIptvProbeStatus();
      setProbe(st);
    } catch {
      /* ignore */
    }
  };

  const doAddCustom = async () => {
    if (!canEdit || busy) return;
    const url = newUrl.trim();
    if (!url) {
      showAppToast("请填写订阅或直链地址");
      return;
    }
    setBusy(true);
    try {
      const payload: Partial<ExternalSourceEntry> =
        newMode === "subscription"
          ? {
              name: newName.trim() || "自定义订阅源",
              mode: "subscription",
              enabled: true,
              subscriptionUrl: url,
              group: newGroup.trim() || undefined,
              userAgent: newUa.trim() || undefined,
              useProxy: newUseProxy,
            }
          : {
              name: newName.trim() || "自定义频道",
              mode: "direct",
              enabled: true,
              m3u8Url: url,
              group: newGroup.trim() || "自定义频道",
              userAgent: newUa.trim() || undefined,
              useProxy: newUseProxy,
            };
      await addIptvExternalSource(payload);
      // 紧接着立即拉取一次最新列表
      const refreshed = await fetchIptvExternalSources();
      const list = refreshed.data?.sources || [];
      if (newMode === "subscription" && list.length > 0) {
        await postIptvExternalSourcesAction({ action: "update", index: list.length - 1 }).catch(
          () => {},
        );
      }
      setNewName("");
      setNewUrl("");
      setNewGroup("");
      setNewUa("");
      setNewUseProxy(false);
      showAppToast("已添加并同步外部源");
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      await load();
    } catch (e) {
      showAppToast(`添加失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleAddCustom = () => {
    if (!canEdit || busy) return;
    const url = newUrl.trim();
    if (!url) {
      showAppToast("请填写订阅或直链地址");
      return;
    }
    const label = newName.trim() || (newMode === "subscription" ? "自定义订阅源" : "自定义直播频道");
    askConfirmEnable(
      `自定义直播源「${label}」`,
      () => doAddCustom(),
      `将接入外部地址：${url}`,
    );
  };

  const hasPreset = (p: IptvCommunityPreset) =>
    sources.some((s) => (s.subscriptionUrl || s.m3u8Url || "").trim() === p.url);

  const doImportPreset = async (preset: IptvCommunityPreset) => {
    if (!canEdit || busy) return;
    if (hasPreset(preset)) {
      showAppToast("该推荐源已在外部源列表中");
      return;
    }
    setBusy(true);
    try {
      await addIptvExternalSource({
        name: preset.name,
        mode: "subscription",
        enabled: true,
        subscriptionUrl: preset.url,
        group: preset.group,
        useProxy: preset.useProxy,
      });
      const refreshed = await fetchIptvExternalSources();
      const list = refreshed.data?.sources || [];
      if (list.length > 0) {
        await postIptvExternalSourcesAction({ action: "update", index: list.length - 1 }).catch(
          () => {},
        );
      }
      showAppToast(`已导入并合并「${preset.name}」`);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      await load();
    } catch (e) {
      showAppToast(`导入失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBusy(false);
    }
  };

  const handleImportPreset = (preset: IptvCommunityPreset) => {
    if (!canEdit || busy) return;
    if (hasPreset(preset)) {
      showAppToast("该推荐源已在外部源列表中");
      return;
    }
    askConfirmEnable(
      `社区直播订阅「${preset.name}」`,
      () => doImportPreset(preset),
      preset.description,
    );
  };

  if (!running) {
    return (
      <SettingsGroup title="自定义源与推荐订阅">
        <div className="spg-row is-block">
          <span className="spg-val-muted">请先启动内置直播源引擎</span>
        </div>
      </SettingsGroup>
    );
  }

  return (
    <div className="dme-tab-pane">
      {/* ── 失效检测实时进度条 ── */}
      {probe && (probe.running || (probe.total ?? 0) > 0) && (
        <div className="iptv-progress-card">
          <div className="iptv-progress-head">
            <span className="iptv-progress-title">
              失效检测：{probe.sourceName || "自定义源"}（{probe.done ?? 0} / {probe.total ?? 0}）
            </span>
            <div className="spg-inline-group">
              <span className="iptv-tag is-ok">可用 {probe.alive ?? 0}</span>
              <span className="iptv-tag is-err">失效 {probe.dead ?? 0}</span>
              {probe.running ? (
                <button type="button" className="spg-btn" onClick={() => void handleStopProbe()}>
                  <IcoStop size={12} />
                  <span>停止</span>
                </button>
              ) : (
                <button type="button" className="spg-btn" onClick={() => setProbe(null)}>
                  <span>关闭</span>
                </button>
              )}
            </div>
          </div>
          {(probe.total ?? 0) > 0 && (
            <div className="iptv-progress-track">
              <div
                className="iptv-progress-fill"
                style={{
                  width: `${Math.min(100, Math.round(((probe.done ?? 0) / (probe.total || 1)) * 100))}%`,
                }}
              />
            </div>
          )}
        </div>
      )}

      {/* ── 已接入的自定义源列表 ── */}
      <SettingsGroup
        title={`自定义订阅与直链源（${sources.length} 条，另有内置单源 ${builtInCount} 条）`}
        action={
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              onClick={() => setShowPresets((v) => !v)}
            >
              <IcoSparkles size={13} />
              <span>{showPresets ? "收起推荐多源" : "社区推荐与 Docker 源"}</span>
            </button>
            <button
              type="button"
              className="spg-btn"
              disabled={loading}
              onClick={() => void load()}
            >
              <IcoRefresh size={13} />
              <span>刷新</span>
            </button>
          </div>
        }
      >
        {sources.length === 0 ? (
          <div className="spg-row is-block">
            <span className="spg-val-muted">
              当前暂无自定义外部源，可从下方一键导入社区精选源或接入本地 Docker（uhdiptv / Guovin）
            </span>
          </div>
        ) : (
          <div className="iptv-src-list">
            {sources.map((src, idx) => {
              const addr = src.subscriptionUrl || src.m3u8Url || src.webUrl || "";
              const enabled = src.enabled !== false;
              const chCount = Array.isArray(src.parsedChannels) ? src.parsedChannels.length : 0;
              return (
                <div key={src.id || `${idx}-${addr}`} className={`iptv-src-item${enabled ? "" : " is-disabled"}`}>
                  <div className="iptv-src-top">
                    <div className="iptv-src-main">
                      <div className="iptv-src-title-row">
                        <span className="iptv-src-name">{src.name || "未命名源"}</span>
                        <span className="iptv-tag">
                          {src.mode === "subscription"
                            ? "M3U / TXT 订阅"
                            : src.mode === "direct"
                              ? "直链"
                              : src.mode}
                        </span>
                        {src.useProxy && <span className="iptv-tag is-accent">走代理</span>}
                        {chCount > 0 && <span className="iptv-tag is-ok">{chCount} 频道</span>}
                      </div>
                      <div className="iptv-src-url">{addr}</div>
                    </div>

                    <div className="iptv-src-actions">
                      <SettingsSwitch
                        ariaLabel={`启用 ${src.name}`}
                        checked={enabled}
                        disabled={!canEdit || busy}
                        onChange={(v) => void handleToggle(idx, v)}
                      />
                      {canEdit && (
                        <>
                          <button
                            type="button"
                            className="spg-btn"
                            disabled={busy}
                            onClick={() => void handleUpdateOne(idx)}
                          >
                            <IcoRefresh size={13} />
                            <span>更新</span>
                          </button>
                          <button
                            type="button"
                            className="spg-btn"
                            disabled={!!probe?.running}
                            onClick={() => void handleProbe(src, idx)}
                          >
                            <IcoWifi size={13} />
                            <span>测活</span>
                          </button>
                          <button
                            type="button"
                            className="spg-btn"
                            disabled={busy}
                            onClick={() => void handleRemove(idx)}
                          >
                            <IcoTrash size={13} />
                          </button>
                        </>
                      )}
                    </div>
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </SettingsGroup>

      {/* ── 一键融合导入社区推荐多源与本地 Docker 源 ── */}
      {showPresets && (
        <SettingsGroup title="一键融合导入：社区精选多源与本地 Docker 源">
          <div className="iptv-preset-grid">
            {COMMUNITY_IPTV_PRESETS.map((p) => {
              const exists = hasPreset(p);
              return (
                <div key={p.key} className="iptv-preset-card">
                  <div>
                    <div className="iptv-src-title-row" style={{ marginBottom: 4 }}>
                      <span className="iptv-preset-name">{p.name}</span>
                      <span className="iptv-tag">{PRESET_CAT[p.category]}</span>
                    </div>
                    <div className="iptv-preset-desc">{p.description}</div>
                  </div>
                  <div className="iptv-preset-foot">
                    <span className="iptv-tag">{p.useProxy ? "建议代理" : "高速直连"}</span>
                    <button
                      type="button"
                      className={`spg-btn${exists ? "" : " is-primary"}`}
                      disabled={!canEdit || busy || exists}
                      onClick={() => void handleImportPreset(p)}
                    >
                      <IcoPlus size={13} />
                      <span>{exists ? "已导入" : "一键融合"}</span>
                    </button>
                  </div>
                </div>
              );
            })}
          </div>
        </SettingsGroup>
      )}

      {/* ── 手动添加自定义订阅源或单台直链 ── */}
      {canEdit && (
        <SettingsGroup title="手动添加外部订阅或直链">
          <div className="spg-row is-block">
            <div className="dme-form-grid">
              <div className="dme-form-cell">
                <label className="dme-form-label">源名称</label>
                <input
                  className="spg-input"
                  placeholder="例如：自建 4K 源 / 家里组播"
                  value={newName}
                  onChange={(e) => setNewName(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">接入方式</label>
                <select
                  className="spg-input"
                  value={newMode}
                  onChange={(e) =>
                    setNewMode(e.target.value === "direct" ? "direct" : "subscription")
                  }
                >
                  <option value="subscription">M3U / TXT 订阅地址</option>
                  <option value="direct">单个频道 M3U8 直链</option>
                </select>
              </div>
              <div className="dme-form-cell" style={{ gridColumn: "1 / -1" }}>
                <label className="dme-form-label">地址 URL</label>
                <input
                  className="spg-input"
                  placeholder="https://example.com/iptv.m3u 或 http://127.0.0.1:38766/4kfifa.m3u"
                  value={newUrl}
                  onChange={(e) => setNewUrl(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">归属分组（可选）</label>
                <input
                  className="spg-input"
                  placeholder="留空则沿用源自带分组"
                  value={newGroup}
                  onChange={(e) => setNewGroup(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">自定义 User-Agent（可选）</label>
                <input
                  className="spg-input"
                  placeholder="例如 okHttp/Mod-1.5.0.0"
                  value={newUa}
                  onChange={(e) => setNewUa(e.target.value)}
                />
              </div>
            </div>
            <div className="dme-toolbar" style={{ marginTop: 12 }}>
              <label className="spg-inline-group" style={{ cursor: "pointer", fontSize: 13 }}>
                <SettingsSwitch
                  ariaLabel="经网络代理拉取与转发"
                  checked={newUseProxy}
                  onChange={setNewUseProxy}
                />
                <span>经网络代理拉取与转发</span>
              </label>
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={busy || !newUrl.trim()}
                onClick={() => void handleAddCustom()}
              >
                <IcoPlus size={13} />
                <span>添加并拉取</span>
              </button>
            </div>
          </div>
        </SettingsGroup>
      )}
      {confirmModal}
    </div>
  );
}
