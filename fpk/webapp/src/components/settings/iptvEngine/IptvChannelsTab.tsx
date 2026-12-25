// components/settings/iptvEngine/IptvChannelsTab.tsx —— 我的频道（800+ 频道浏览）、多配置档切换与分组显示/隐藏编排、一键试播。
import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Eye as IcoEye,
  EyeOff as IcoEyeOff,
  Play as IcoPlay,
  Plus as IcoPlus,
  Radio as IcoRadio,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  Trash2 as IcoTrash,
  Tv as IcoTv,
} from "@/components/icons";
import {
  fetchIptvMyPlaylist,
  fetchIptvPlaylistConfig,
  fetchIptvProfiles,
  postIptvProfileAction,
  saveIptvPlaylistConfig,
} from "../../../lib/builtinIptv/api";
import type {
  AkiraPlaylistChannel,
  AkiraPlaylistConfig,
  AkiraPlaylistGroup,
  AkiraPlaylistProfile,
} from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { emitLocal } from "../../../platform";
import { SettingsGroup } from "../SettingsControls";

export function IptvChannelsTab({
  canEdit,
  running,
  passPrefix,
  refreshTick,
}: {
  canEdit: boolean;
  running: boolean;
  passPrefix: string;
  refreshTick: number;
}) {
  const [profiles, setProfiles] = useState<AkiraPlaylistProfile[]>([]);
  const [profileId, setProfileId] = useState("default");
  const [groups, setGroups] = useState<AkiraPlaylistGroup[]>([]);
  const [origGroups, setOrigGroups] = useState<AkiraPlaylistGroup[]>([]);
  const [plConfig, setPlConfig] = useState<AkiraPlaylistConfig>({});
  const [loading, setLoading] = useState(false);
  const [selectedGroup, setSelectedGroup] = useState("");
  const [query, setQuery] = useState("");
  const [newProfileName, setNewProfileName] = useState("");

  const load = useCallback(
    async (pid = profileId) => {
      if (!running) return;
      setLoading(true);
      try {
        const [profs, pl, cfg] = await Promise.all([
          fetchIptvProfiles().catch(() => [{ id: "default", name: "默认配置档" }]),
          fetchIptvMyPlaylist(pid),
          fetchIptvPlaylistConfig(pid).catch(() => ({})),
        ]);
        setProfiles(profs.length ? profs : [{ id: "default", name: "默认配置档" }]);
        setGroups(pl.data);
        setOrigGroups(pl.originalData);
        setPlConfig(cfg);
      } catch (e) {
        showAppToast(`加载频道列表失败：${e instanceof Error ? e.message : String(e)}`);
      } finally {
        setLoading(false);
      }
    },
    [running, profileId],
  );

  useEffect(() => {
    void load(profileId);
  }, [load, profileId, refreshTick]);

  const deletedGroups = useMemo(() => new Set(plConfig.deletedGroups || []), [plConfig]);

  const filteredChannels = useMemo(() => {
    const kw = query.trim().toLowerCase();
    const out: Array<AkiraPlaylistChannel & { groupName: string }> = [];
    for (const g of groups) {
      if (g.name === "公告") continue;
      if (selectedGroup && g.name !== selectedGroup) continue;
      for (const ch of g.channels || []) {
        if (kw && !`${ch.name} ${g.name}`.toLowerCase().includes(kw)) continue;
        out.push({ ...ch, groupName: g.name });
      }
    }
    return out;
  }, [groups, selectedGroup, query]);

  const visibleChannels = filteredChannels.slice(0, 120);

  const toggleHideGroup = async (groupName: string) => {
    if (!canEdit) return;
    const nextDeleted = new Set(plConfig.deletedGroups || []);
    const hiding = !nextDeleted.has(groupName);
    if (hiding) nextDeleted.add(groupName);
    else nextDeleted.delete(groupName);
    const nextCfg: AkiraPlaylistConfig = {
      ...plConfig,
      deletedGroups: [...nextDeleted],
    };
    try {
      await saveIptvPlaylistConfig(nextCfg, profileId);
      showAppToast(hiding ? `已隐藏分组「${groupName}」` : `已恢复分组「${groupName}」`);
      window.dispatchEvent(new Event("anibox:iptv-changed"));
      await load(profileId);
    } catch (e) {
      showAppToast(`保存编排失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handleCreateProfile = async () => {
    const name = newProfileName.trim();
    if (!canEdit || !name) return;
    const id = name
      .toLowerCase()
      .replace(/[^a-z0-9_-]/g, "")
      .slice(0, 24) || `p_${Date.now().toString(36).slice(-5)}`;
    try {
      await postIptvProfileAction({ action: "create", id, name, from: profileId });
      setNewProfileName("");
      setProfileId(id);
      showAppToast(`已创建配置档「${name}」`);
      await load(id);
    } catch (e) {
      showAppToast(`创建失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handleDeleteProfile = async (id: string) => {
    if (!canEdit || id === "default") return;
    try {
      await postIptvProfileAction({ action: "delete", id });
      setProfileId("default");
      showAppToast("已删除配置档");
      await load("default");
    } catch (e) {
      showAppToast(`删除失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handlePlayChannel = (ch: AkiraPlaylistChannel) => {
    // 频道在 interface.txt 中存的是 ${replace}/... 模板或外链：替换为同源 /iptv<passPrefix>/...
    let playUrl = String(ch.url || "");
    if (playUrl.includes("${replace}")) {
      playUrl = playUrl.replaceAll("${replace}", `/iptv${passPrefix}`);
      // 网页试播尽量走 /proxy/ 全代理模式避免 CORS
      playUrl = playUrl.replace(/\/iptv(\/[^/]+)?\/(\d+)$/, "/iptv$1/proxy/$2.m3u8");
    }
    emitLocal("webapp-play-live", { title: ch.name, url: playUrl });
  };

  if (!running) {
    return (
      <SettingsGroup title="我的频道与编排">
        <div className="spg-row is-block">
          <span className="spg-val-muted">请先启动内置直播源引擎</span>
        </div>
      </SettingsGroup>
    );
  }

  return (
    <div className="dme-tab-pane">
      {/* ── 多配置档（Profile）管理 ── */}
      <SettingsGroup title="多配置档（可为电视、手机、家人分发不同频道组合）">
        <div className="spg-row is-block">
          <div className="dme-toolbar" style={{ marginBottom: 10 }}>
            <div className="dme-cat-bar">
              {profiles.map((p) => (
                <button
                  key={p.id}
                  type="button"
                  className={`dme-subtab-btn${profileId === p.id ? " on" : ""}`}
                  onClick={() => {
                    setProfileId(p.id);
                    setSelectedGroup("");
                  }}
                >
                  {p.name || p.id}
                </button>
              ))}
            </div>
            {canEdit && profileId !== "default" && (
              <button
                type="button"
                className="spg-btn"
                onClick={() => void handleDeleteProfile(profileId)}
              >
                <IcoTrash size={13} />
                <span>删除当前档</span>
              </button>
            )}
          </div>
          {canEdit && (
            <div className="spg-input-row">
              <input
                className="spg-input"
                placeholder="新建配置档名称（如：客厅电视、体育专属）"
                value={newProfileName}
                onChange={(e) => setNewProfileName(e.target.value)}
              />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={!newProfileName.trim()}
                onClick={() => void handleCreateProfile()}
              >
                <IcoPlus size={13} />
                <span>新建档</span>
              </button>
            </div>
          )}
        </div>
      </SettingsGroup>

      {/* ── 频道列表与分组编排 ── */}
      <SettingsGroup
        title={`频道浏览与分组开关（当前匹配 ${filteredChannels.length} 个频道）`}
        action={
          <button
            type="button"
            className="spg-btn"
            disabled={loading}
            onClick={() => void load(profileId)}
          >
            <IcoRefresh size={13} />
            <span>{loading ? "加载中…" : "刷新"}</span>
          </button>
        }
      >
        <div className="spg-row is-block">
          <div className="dme-toolbar" style={{ marginBottom: 10 }}>
            <div className="dme-search-box">
              <IcoSearch size={14} className="dme-search-ico" />
              <input
                className="dme-search-input"
                placeholder="搜索频道名或分组（如 CCTV、凤凰、NBA、翡翠、广播）"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
              />
            </div>
            {canEdit && selectedGroup && (
              <button
                type="button"
                className="spg-btn"
                onClick={() => void toggleHideGroup(selectedGroup)}
              >
                <IcoEyeOff size={13} />
                <span>隐藏「{selectedGroup}」</span>
              </button>
            )}
          </div>

          <div className="dme-cat-bar">
            <button
              type="button"
              className={`dme-meta-chip${selectedGroup === "" ? " is-ok" : ""}`}
              style={{ cursor: "pointer" }}
              onClick={() => setSelectedGroup("")}
            >
              全部分组
            </button>
            {groups
              .filter((g) => g.name !== "公告")
              .map((g) => (
                <button
                  key={g.name}
                  type="button"
                  className={`dme-meta-chip${selectedGroup === g.name ? " is-ok" : ""}`}
                  style={{ cursor: "pointer" }}
                  onClick={() => setSelectedGroup(selectedGroup === g.name ? "" : g.name)}
                >
                  {g.name} {g.channels?.length || 0}
                </button>
              ))}
          </div>

          {canEdit && deletedGroups.size > 0 && (
            <div style={{ marginTop: 10, display: "flex", flexWrap: "wrap", gap: 6, alignItems: "center" }}>
              <span className="spg-val-muted" style={{ fontSize: 12 }}>
                已隐藏分组（点击恢复）：
              </span>
              {[...deletedGroups].map((hg) => (
                <button
                  key={hg}
                  type="button"
                  className="spg-btn"
                  onClick={() => void toggleHideGroup(hg)}
                >
                  <IcoEye size={12} />
                  <span>{hg}</span>
                </button>
              ))}
            </div>
          )}
        </div>

        {visibleChannels.length === 0 ? (
          <div className="spg-row is-block">
            <span className="spg-val-muted">
              {loading
                ? "正在读取频道列表…"
                : origGroups.length === 0
                  ? "引擎正在初始化首次抓取（约需 20-30 秒），请稍后点击刷新"
                  : "未匹配到频道"}
            </span>
          </div>
        ) : (
          <div className="iptv-ch-list">
            {visibleChannels.map((ch, idx) => (
              <div key={`${ch.groupName}-${ch.name}-${idx}`} className="iptv-ch-row">
                <div className="iptv-ch-head" onClick={() => handlePlayChannel(ch)}>
                  <div className="iptv-ch-left">
                    <span className="iptv-ch-logo">
                      {ch.logo ? (
                        <img
                          src={ch.logo.replaceAll("${replace}", `/iptv${passPrefix}`)}
                          alt=""
                          loading="lazy"
                          referrerPolicy="no-referrer"
                        />
                      ) : ch.radio ? (
                        <IcoRadio size={15} />
                      ) : (
                        <IcoTv size={15} />
                      )}
                    </span>
                    <div className="iptv-ch-meta">
                      <span className="iptv-ch-name">{ch.name}</span>
                      <div className="iptv-ch-sub">
                        <span className="iptv-tag">{ch.groupName}</span>
                        {ch.radio && <span className="iptv-tag is-accent">广播电台</span>}
                      </div>
                    </div>
                  </div>
                  <button
                    type="button"
                    className="spg-btn is-primary"
                    onClick={(e) => {
                      e.stopPropagation();
                      handlePlayChannel(ch);
                    }}
                  >
                    <IcoPlay size={13} />
                    <span>试播</span>
                  </button>
                </div>
              </div>
            ))}
          </div>
        )}

        {filteredChannels.length > 120 && (
          <div className="spg-row is-block">
            <span className="spg-val-muted">
              当前展示前 120 个频道，请通过分组标签或关键字搜索定位
            </span>
          </div>
        )}
      </SettingsGroup>
    </div>
  );
}
