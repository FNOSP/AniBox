// components/settings/iptvEngine/IptvChannelsTab.tsx —— 已清洗频道预览、多线路测速详情与一键试播。
import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Play as IcoPlay,
  Radio as IcoRadio,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  Tv as IcoTv,
  Wifi as IcoWifi,
} from "@/components/icons";
import {
  fetchIptvChannels,
  formatSpeedKB,
  probeIptvChannelLines,
} from "../../../lib/iptvEngine/api";
import type {
  IptvChannelEntry,
  IptvChannelsPayload,
  IptvStreamLine,
} from "../../../lib/iptvEngine/types";
import { showAppToast } from "../../../lib/metaApply";
import { emitLocal } from "../../../platform";
import { SettingsGroup } from "../SettingsControls";

export function IptvChannelsTab({
  refreshTick,
}: {
  refreshTick: number;
}) {
  const [payload, setPayload] = useState<IptvChannelsPayload | null>(null);
  const [loading, setLoading] = useState(false);
  const [kind, setKind] = useState<"all" | "tv" | "radio">("all");
  const [group, setGroup] = useState<string>("");
  const [query, setQuery] = useState<string>("");
  const [expandedId, setExpandedId] = useState<string>("");
  const [probingId, setProbingId] = useState<string>("");

  const loadChannels = useCallback(async () => {
    setLoading(true);
    try {
      const data = await fetchIptvChannels();
      setPayload(data);
    } catch (e) {
      showAppToast(`读取频道失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadChannels();
  }, [loadChannels, refreshTick]);

  const filteredChannels = useMemo(() => {
    if (!payload) return [];
    const kw = query.trim().toLowerCase();
    const out: IptvChannelEntry[] = [];
    for (const g of payload.groups) {
      if (group && g.name !== group) continue;
      for (const ch of g.channels) {
        if (kind !== "all" && ch.kind !== kind) continue;
        if (kw && !`${ch.name} ${g.name}`.toLowerCase().includes(kw)) continue;
        out.push(ch);
      }
    }
    return out;
  }, [payload, group, kind, query]);

  const visibleChannels = filteredChannels.slice(0, 120);

  const handleProbeChannel = async (ch: IptvChannelEntry) => {
    if (probingId) return;
    setProbingId(ch.id);
    try {
      const lines = await probeIptvChannelLines(ch.id);
      setPayload((prev) => {
        if (!prev) return prev;
        return {
          ...prev,
          groups: prev.groups.map((g) => ({
            ...g,
            channels: g.channels.map((c) => (c.id === ch.id ? { ...c, lines } : c)),
          })),
        };
      });
      const alive = lines.filter((l) => l.alive).length;
      showAppToast(`「${ch.name}」复测完成：${alive} / ${lines.length} 条可用`);
    } catch (e) {
      showAppToast(`复测失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setProbingId("");
    }
  };

  const handlePlayLine = (ch: IptvChannelEntry, lineIdx: number, line: IptvStreamLine) => {
    const useRelay = payload?.relayMode !== "direct";
    const playUrl = useRelay
      ? `/app/anibox/api/bridge/iptv-engine/relay?id=${encodeURIComponent(ch.id)}&line=${lineIdx}`
      : line.url;
    emitLocal("webapp-play-live", { title: ch.name, url: playUrl });
  };

  return (
    <div className="dme-tab-pane">
      <SettingsGroup
        title={`清洗结果预览（匹配 ${filteredChannels.length} 个频道）`}
        action={
          <button
            type="button"
            className="spg-btn"
            disabled={loading}
            onClick={() => void loadChannels()}
          >
            <IcoRefresh size={13} />
            <span>{loading ? "加载中…" : "刷新列表"}</span>
          </button>
        }
      >
        <div className="spg-row is-block">
          <div className="dme-toolbar" style={{ marginBottom: 10 }}>
            <div className="dme-search-box">
              <IcoSearch size={14} className="dme-search-ico" />
              <input
                className="dme-search-input"
                placeholder="搜索频道名称或分组"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
            </div>
            <div className="dme-cat-bar">
              {(
                [
                  { k: "all", label: "全部" },
                  { k: "tv", label: "电视频道" },
                  { k: "radio", label: "FM 广播" },
                ] as const
              ).map((it) => (
                <button
                  key={it.k}
                  type="button"
                  className={`dme-subtab-btn${kind === it.k ? " on" : ""}`}
                  onClick={() => setKind(it.k)}
                >
                  {it.label}
                </button>
              ))}
            </div>
          </div>

          {payload && payload.groupMeta.length > 0 && (
            <div className="dme-cat-bar">
              <button
                type="button"
                className={`dme-meta-chip${group === "" ? " is-ok" : ""}`}
                style={{ cursor: "pointer" }}
                onClick={() => setGroup("")}
              >
                全部分组
              </button>
              {payload.groupMeta.slice(0, 24).map((gm) => (
                <button
                  key={gm.name}
                  type="button"
                  className={`dme-meta-chip${group === gm.name ? " is-ok" : ""}`}
                  style={{ cursor: "pointer" }}
                  onClick={() => setGroup(group === gm.name ? "" : gm.name)}
                >
                  {gm.name} {gm.count}
                </button>
              ))}
            </div>
          )}
        </div>

        {visibleChannels.length === 0 ? (
          <div className="spg-row is-block">
            <span className="spg-val-muted">
              {loading
                ? "正在加载频道快照…"
                : "暂无频道数据，请点击上方「立即更新」拉取并清洗订阅源"}
            </span>
          </div>
        ) : (
          <div className="iptv-ch-list">
            {visibleChannels.map((ch) => {
              const expanded = expandedId === ch.id;
              const bestLine = ch.lines[0];
              const aliveCount = ch.lines.filter((l) => l.alive).length;
              return (
                <div key={ch.id} className="iptv-ch-row">
                  <div
                    className="iptv-ch-head"
                    onClick={() => setExpandedId(expanded ? "" : ch.id)}
                  >
                    <div className="iptv-ch-left">
                      <span className="iptv-ch-logo">
                        {ch.logo ? (
                          <img src={ch.logo} alt="" loading="lazy" referrerPolicy="no-referrer" />
                        ) : ch.kind === "radio" ? (
                          <IcoRadio size={15} />
                        ) : (
                          <IcoTv size={15} />
                        )}
                      </span>
                      <div className="iptv-ch-meta">
                        <span className="iptv-ch-name">{ch.name}</span>
                        <div className="iptv-ch-sub">
                          <span className="iptv-tag">{ch.group}</span>
                          <span className={`iptv-tag${aliveCount > 0 ? " is-ok" : " is-err"}`}>
                            {aliveCount} / {ch.lines.length} 线路
                          </span>
                          {bestLine?.latencyMs ? (
                            <span className="iptv-tag">{bestLine.latencyMs}ms</span>
                          ) : null}
                          {bestLine?.speedBps ? (
                            <span className="iptv-tag">{formatSpeedKB(bestLine.speedBps)}</span>
                          ) : null}
                        </div>
                      </div>
                    </div>

                    <div
                      className="iptv-src-actions"
                      onClick={(e) => e.stopPropagation()}
                    >
                      <button
                        type="button"
                        className="spg-btn"
                        disabled={probingId === ch.id}
                        onClick={() => void handleProbeChannel(ch)}
                      >
                        <IcoWifi size={13} />
                        <span>{probingId === ch.id ? "测速中…" : "复测"}</span>
                      </button>
                      {bestLine && (
                        <button
                          type="button"
                          className="spg-btn is-primary"
                          onClick={() => handlePlayLine(ch, 0, bestLine)}
                        >
                          <IcoPlay size={13} />
                          <span>试播</span>
                        </button>
                      )}
                    </div>
                  </div>

                  {expanded && (
                    <div className="iptv-lines-box">
                      {ch.lines.map((ln, li) => (
                        <div key={`${ch.id}_${li}`} className="iptv-line-row">
                          <span className="iptv-line-url" title={ln.url}>
                            {ln.url}
                          </span>
                          <div className="iptv-line-right">
                            {ln.sourceName && <span className="iptv-tag">{ln.sourceName}</span>}
                            <span className="iptv-tag">{ln.ipv6 ? "IPv6" : "IPv4"}</span>
                            <span className={`iptv-tag ${ln.alive ? "is-ok" : "is-err"}`}>
                              {ln.checked ? (ln.alive ? "可用" : ln.error || "失效") : "未测"}
                            </span>
                            {ln.latencyMs ? <span className="iptv-tag">{ln.latencyMs}ms</span> : null}
                            {ln.speedBps ? (
                              <span className="iptv-tag">{formatSpeedKB(ln.speedBps)}</span>
                            ) : null}
                            <button
                              type="button"
                              className="spg-btn"
                              onClick={() => handlePlayLine(ch, li, ln)}
                            >
                              <IcoPlay size={12} />
                              <span>播放</span>
                            </button>
                          </div>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              );
            })}
          </div>
        )}

        {filteredChannels.length > 120 && (
          <div className="spg-row is-block">
            <span className="spg-val-muted">
              当前仅展示前 120 条结果，请通过上方分组标签或关键字精准筛选
            </span>
          </div>
        )}
      </SettingsGroup>
    </div>
  );
}
