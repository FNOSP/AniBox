// 桌面端发现页新版「直播 IPTV」主视图（绑定 NAS 增强服务后自动拉取与同步）
import "../../../styles/79-discover-iptv.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  LayoutGrid as IcoGrid,
  LayoutList as IcoList,
  RefreshCw as IcoRefresh,
  Search as IcoSearch,
  Settings as IcoSettings,
  X as IcoClose,
} from "@/components/icons";
import { useRefresh } from "../../../hooks/useRefresh";
import { IptvGridCard, IptvListRow, IptvRecentCard } from "./IptvChannelCard";
import { IptvGuideCard } from "./IptvGuideCard";
import {
  loadFavorites,
  loadRecents,
  loadViewMode,
  pushRecent,
  saveFavorites,
  saveViewMode,
  type StoredChannel,
} from "./storage";
import {
  formatNasHost,
  formatUpdatedTime,
  isRadioChannel,
  type FlatIptvChannel,
  type IptvViewMode,
  type NasIptvCatalogResponse,
} from "./types";

const GROUP_ALL = "__all__";
const GROUP_FAV = "__fav__";

export function DiscoverIptvView({
  active,
  onOpenNasSettings,
}: {
  active: boolean;
  onOpenNasSettings: () => void;
}) {
  const [catalog, setCatalog] = useState<NasIptvCatalogResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [group, setGroup] = useState<string>(GROUP_ALL);
  const [query, setQuery] = useState("");
  const [viewMode, setViewMode] = useState<IptvViewMode>(loadViewMode);
  const [favorites, setFavorites] = useState<StoredChannel[]>(loadFavorites);
  const [recents, setRecents] = useState<StoredChannel[]>(loadRecents);
  const [playingName, setPlayingName] = useState("");
  const [playErr, setPlayErr] = useState("");

  const searchRef = useRef<HTMLInputElement | null>(null);
  const chipsRef = useRef<HTMLDivElement | null>(null);
  const reqSeqRef = useRef(0);
  const fetchedOnceRef = useRef(false);
  const dirtyRef = useRef(false);
  const activeRef = useRef(active);
  activeRef.current = active;
  const { tick: refreshTick, reportBusy } = useRefresh();
  const lastRefreshTick = useRef(refreshTick);

  const fetchCatalog = useCallback(
    async (force: boolean, fromGlobalRefresh = false) => {
      const seq = ++reqSeqRef.current;
      setLoading(true);
      if (fromGlobalRefresh) reportBusy("iptv", true);
      try {
        const res = await invoke<NasIptvCatalogResponse>("nas_iptv_channels_get", { force });
        if (seq !== reqSeqRef.current) return;
        setCatalog(res);
      } catch (e) {
        if (seq !== reqSeqRef.current) return;
        setCatalog({
          status: "error",
          message: String(e),
          nasUrl: "",
          updated: 0,
          stale: false,
          groups: [],
          totalChannels: 0,
          multiLine: 0,
        });
      } finally {
        if (seq === reqSeqRef.current) setLoading(false);
        if (fromGlobalRefresh) reportBusy("iptv", false);
      }
    },
    [reportBusy],
  );

  // 首次激活本页签或被后台标记过期时加载（不把 catalog 放进依赖，避免 setCatalog 触发无限重拉死循环）
  useEffect(() => {
    if (!active) return;
    if (!fetchedOnceRef.current) {
      fetchedOnceRef.current = true;
      dirtyRef.current = false;
      void fetchCatalog(false);
    } else if (dirtyRef.current) {
      dirtyRef.current = false;
      void fetchCatalog(true);
    }
  }, [active, fetchCatalog]);

  // 监听 NAS 服务配置保存/激活事件：激活态立即刷新，非激活态仅标记待刷新
  useEffect(() => {
    const onNasChanged = () => {
      if (activeRef.current) {
        dirtyRef.current = false;
        void fetchCatalog(true);
      } else {
        dirtyRef.current = true;
      }
    };
    window.addEventListener("anibox:nas-service-changed", onNasChanged);
    window.addEventListener("anibox:iptv-changed", onNasChanged);
    return () => {
      window.removeEventListener("anibox:nas-service-changed", onNasChanged);
      window.removeEventListener("anibox:iptv-changed", onNasChanged);
    };
  }, [fetchCatalog]);

  // 响应窗口顶栏全局刷新按钮
  useEffect(() => {
    if (!active || refreshTick === lastRefreshTick.current) return;
    lastRefreshTick.current = refreshTick;
    void fetchCatalog(true, true);
  }, [active, refreshTick, fetchCatalog]);

  // FPK 直播源引擎冷启动初始化中：每 5 秒自动轮询直到就绪（窗口隐藏时暂停，切回立即补拉）
  useEffect(() => {
    if (!active || catalog?.status !== "initializing") return;
    const timer = window.setInterval(() => {
      if (!document.hidden) void fetchCatalog(true);
    }, 5000);
    const onVis = () => {
      if (!document.hidden) void fetchCatalog(true);
    };
    document.addEventListener("visibilitychange", onVis);
    return () => {
      window.clearInterval(timer);
      document.removeEventListener("visibilitychange", onVis);
    };
  }, [active, catalog?.status, fetchCatalog]);

  // 横向分组胶囊支持鼠标滚轮顺滑横滚
  const handleChipsWheel = (e: React.WheelEvent<HTMLDivElement>) => {
    const el = chipsRef.current;
    if (!el || Math.abs(e.deltaY) <= Math.abs(e.deltaX)) return;
    if (el.scrollWidth > el.clientWidth) {
      el.scrollLeft += e.deltaY;
    }
  };

  const groups = catalog?.groups ?? [];

  // 扁平频道索引（用于把收藏/最近观看自动对齐到最新线路）
  const liveMap = useMemo(() => {
    const map = new Map<string, FlatIptvChannel>();
    for (const g of groups) {
      for (const ch of g.channels) {
        if (!map.has(ch.name)) {
          map.set(ch.name, {
            ...ch,
            group: g.name,
            isRadio: isRadioChannel(g.name, ch.name),
          });
        }
      }
    }
    return map;
  }, [groups]);

  // 保持当前选中分组有效
  useEffect(() => {
    if (group === GROUP_ALL || group === GROUP_FAV) return;
    if (groups.length > 0 && !groups.some((g) => g.name === group)) {
      setGroup(GROUP_ALL);
    }
  }, [group, groups]);

  const favNameSet = useMemo(() => new Set(favorites.map((f) => f.name)), [favorites]);

  const resolvedRecents = useMemo<FlatIptvChannel[]>(() => {
    return recents.map((item) => {
      const fresh = liveMap.get(item.name);
      if (fresh) return fresh;
      return {
        name: item.name,
        logo: item.logo,
        url: item.url,
        urls: item.urls.length ? item.urls : [item.url],
        ua: item.ua,
        referer: item.referer,
        group: item.group,
        isRadio: item.isRadio ?? isRadioChannel(item.group, item.name),
      };
    });
  }, [recents, liveMap]);

  const visibleChannels = useMemo<FlatIptvChannel[]>(() => {
    const kw = query.trim().toLowerCase();
    let list: FlatIptvChannel[];
    if (group === GROUP_FAV) {
      list = favorites.map((item) => {
        const fresh = liveMap.get(item.name);
        if (fresh) return fresh;
        return {
          name: item.name,
          logo: item.logo,
          url: item.url,
          urls: item.urls.length ? item.urls : [item.url],
          ua: item.ua,
          referer: item.referer,
          group: item.group,
          isRadio: item.isRadio ?? isRadioChannel(item.group, item.name),
        };
      });
    } else if (group === GROUP_ALL) {
      list = groups.flatMap((g) =>
        g.channels.map((ch) => ({
          ...ch,
          group: g.name,
          isRadio: isRadioChannel(g.name, ch.name),
        })),
      );
    } else {
      const target = groups.find((g) => g.name === group);
      list = target
        ? target.channels.map((ch) => ({
            ...ch,
            group: target.name,
            isRadio: isRadioChannel(target.name, ch.name),
          }))
        : [];
    }

    if (!kw) return list;
    return list.filter(
      (ch) => ch.name.toLowerCase().includes(kw) || ch.group.toLowerCase().includes(kw),
    );
  }, [groups, group, query, favorites, liveMap]);

  const toggleFavorite = useCallback((ch: FlatIptvChannel) => {
    setFavorites((prev) => {
      const exists = prev.some((f) => f.name === ch.name);
      const next = exists
        ? prev.filter((f) => f.name !== ch.name)
        : [
            {
              name: ch.name,
              group: ch.group,
              logo: ch.logo,
              url: ch.url,
              urls: ch.urls.length ? ch.urls : [ch.url],
              ua: ch.ua,
              referer: ch.referer,
              isRadio: ch.isRadio,
            },
            ...prev,
          ];
      saveFavorites(next);
      return next;
    });
  }, []);

  const switchView = (mode: IptvViewMode) => {
    setViewMode(mode);
    saveViewMode(mode);
  };

  const playChannel = useCallback(
    async (ch: FlatIptvChannel, exactLineIndex?: number) => {
      if (playingName) return;
      const lineUrl =
        typeof exactLineIndex === "number" ? ch.urls[exactLineIndex] || ch.url : ch.url;
      setPlayErr("");
      setPlayingName(ch.name);
      setRecents((prev) => pushRecent(prev, ch));
      try {
        await invoke("nas_iptv_play", {
          title: ch.name,
          url: lineUrl,
          urls: ch.urls.length ? ch.urls : [lineUrl],
          ua: ch.ua || undefined,
          referer: ch.referer || undefined,
          exactUrl: typeof exactLineIndex === "number",
        });
      } catch (e) {
        setPlayErr(String(e));
      } finally {
        setPlayingName("");
      }
    },
    [playingName],
  );

  // 初始骨架加载
  if (!catalog || (loading && catalog.status !== "ready" && groups.length === 0)) {
    return (
      <div className="dhub-scroll niptv-scroll">
        <div className="niptv-wrap">
          <div className="niptv-sk-bar" />
          <div className="niptv-grid">
            {Array.from({ length: 12 }).map((_, i) => (
              <div key={i} className="niptv-sk-card" />
            ))}
          </div>
        </div>
      </div>
    );
  }

  // 未配对 / 已关闭 / 初始化中 / 连接失败 → 统一液态玻璃引导卡
  if (catalog.status !== "ready" || groups.length === 0) {
    const guideStatus = catalog.status === "ready" ? "initializing" : catalog.status;
    return (
      <div className="dhub-scroll niptv-scroll">
        <IptvGuideCard
          status={guideStatus}
          message={catalog.message}
          onOpenNasSettings={onOpenNasSettings}
          onRetry={() => void fetchCatalog(true)}
        />
      </div>
    );
  }

  const hostLabel = formatNasHost(catalog.nasUrl);
  const updatedLabel = formatUpdatedTime(catalog.updated);

  return (
    <div className="dhub-scroll niptv-scroll">
      <div className="niptv-wrap">
        {/* 顶栏工具条：搜索框 + 视图切换 + 刷新 + NAS 状态 */}
        <div className="niptv-toolbar">
          <div
            className="niptv-search"
            onMouseDown={(e) => {
              const target = e.target as HTMLElement;
              if (target.closest(".niptv-search-clear")) return;
              if (target !== searchRef.current) {
                e.preventDefault();
                searchRef.current?.focus();
              }
            }}
          >
            <IcoSearch size={14} strokeWidth={2} className="niptv-search-ico" />
            <input
              ref={searchRef}
              type="text"
              className="niptv-search-in"
              placeholder={`搜索 ${catalog.totalChannels} 个直播频道或分组`}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === "Escape") setQuery("");
              }}
            />
            {query && (
              <button
                type="button"
                className="niptv-search-clear"
                title="清空搜索"
                onClick={() => setQuery("")}
              >
                <IcoClose size={13} strokeWidth={2.2} />
              </button>
            )}
          </div>

          <div className="niptv-tools">
            <div className="niptv-status-pill" title={`数据来源 ${catalog.nasUrl}`}>
              <span className="niptv-status-dot" aria-hidden="true" />
              <span>NAS {hostLabel}</span>
              {updatedLabel && <span className="niptv-status-time">{updatedLabel}</span>}
            </div>

            <div className="niptv-view-sw" role="group" aria-label="视图切换">
              <button
                type="button"
                className={`niptv-view-btn${viewMode === "grid" ? " on" : ""}`}
                title="网格视图"
                aria-pressed={viewMode === "grid"}
                onClick={() => switchView("grid")}
              >
                <IcoGrid size={14} strokeWidth={2} />
              </button>
              <button
                type="button"
                className={`niptv-view-btn${viewMode === "list" ? " on" : ""}`}
                title="列表视图"
                aria-pressed={viewMode === "list"}
                onClick={() => switchView("list")}
              >
                <IcoList size={14} strokeWidth={2} />
              </button>
            </div>

            <button
              type="button"
              className="niptv-tool-btn"
              title="从 NAS 刷新频道列表"
              disabled={loading}
              onClick={() => void fetchCatalog(true)}
            >
              <IcoRefresh size={14} strokeWidth={2} className={loading ? "niptv-spin" : undefined} />
            </button>

            <button
              type="button"
              className="niptv-tool-btn"
              title="NAS 服务设置"
              onClick={onOpenNasSettings}
            >
              <IcoSettings size={14} strokeWidth={2} />
            </button>
          </div>
        </div>

        {/* 缓存降级或起播错误轻量提示 */}
        {catalog.stale && <div className="niptv-banner warn">{catalog.message}</div>}
        {playErr && <div className="niptv-banner err">{playErr}</div>}

        {/* 最近观看横向轨（无搜索词且处于全部/收藏视图时展示） */}
        {!query.trim() && resolvedRecents.length > 0 && (
          <section className="niptv-sec">
            <div className="niptv-sec-hd">
              <h3>最近观看</h3>
              <span className="niptv-sec-cnt">{resolvedRecents.length}</span>
            </div>
            <div className="niptv-recent-rail">
              {resolvedRecents.map((ch) => (
                <IptvRecentCard
                  key={`recent-${ch.name}`}
                  channel={ch}
                  isPlaying={playingName === ch.name}
                  onPlay={(c) => void playChannel(c)}
                />
              ))}
            </div>
          </section>
        )}

        {/* 分类筛选胶囊轨 */}
        <div
          ref={chipsRef}
          className="niptv-chips"
          role="tablist"
          aria-label="直播频道分组"
          onWheel={handleChipsWheel}
        >
          <button
            type="button"
            role="tab"
            aria-selected={group === GROUP_ALL}
            className={`niptv-chip${group === GROUP_ALL ? " on" : ""}`}
            onClick={() => setGroup(GROUP_ALL)}
          >
            <span>全部</span>
            <span className="niptv-chip-cnt">{catalog.totalChannels}</span>
          </button>
          <button
            type="button"
            role="tab"
            aria-selected={group === GROUP_FAV}
            className={`niptv-chip${group === GROUP_FAV ? " on" : ""}`}
            onClick={() => setGroup(group === GROUP_FAV ? GROUP_ALL : GROUP_FAV)}
          >
            <span>收藏</span>
            {favorites.length > 0 && <span className="niptv-chip-cnt">{favorites.length}</span>}
          </button>
          {groups.map((g) => (
            <button
              key={g.name}
              type="button"
              role="tab"
              aria-selected={group === g.name}
              className={`niptv-chip${group === g.name ? " on" : ""}`}
              onClick={() => setGroup(group === g.name ? GROUP_ALL : g.name)}
            >
              <span>{g.name}</span>
              <span className="niptv-chip-cnt">{g.channels.length}</span>
            </button>
          ))}
        </div>

        {/* 频道主内容区 */}
        {visibleChannels.length === 0 ? (
          <div className="niptv-empty">
            {group === GROUP_FAV && favorites.length === 0
              ? "暂未收藏频道，点击卡片右下角星标即可加入收藏"
              : query.trim()
                ? `未找到与「${query.trim()}」匹配的频道`
                : "当前分组暂无频道"}
          </div>
        ) : viewMode === "grid" ? (
          <div className="niptv-grid">
            {visibleChannels.map((ch, idx) => (
              <IptvGridCard
                key={`${ch.group}-${ch.name}-${idx}`}
                channel={ch}
                index={idx}
                isFavorite={favNameSet.has(ch.name)}
                isPlaying={playingName === ch.name}
                onPlay={(c) => void playChannel(c)}
                onPlayLine={(c, lIdx) => void playChannel(c, lIdx)}
                onToggleFavorite={toggleFavorite}
              />
            ))}
          </div>
        ) : (
          <div className="niptv-list">
            {visibleChannels.map((ch, idx) => (
              <IptvListRow
                key={`${ch.group}-${ch.name}-${idx}`}
                channel={ch}
                isFavorite={favNameSet.has(ch.name)}
                isPlaying={playingName === ch.name}
                onPlay={(c) => void playChannel(c)}
                onPlayLine={(c, lIdx) => void playChannel(c, lIdx)}
                onToggleFavorite={toggleFavorite}
              />
            ))}
          </div>
        )}
      </div>
    </div>
  );
}
