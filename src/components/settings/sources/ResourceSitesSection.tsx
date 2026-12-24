import { useCallback, useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Flame as IcoFlame, RefreshCw as IcoRefresh } from "@/components/icons";

type SiteGroup = { id: string; label: string };
type SiteItem = { name: string; url: string; group: string };
type SitesResp = { groups?: SiteGroup[]; sites?: SiteItem[] };

export function ResourceSitesSection() {
  const [groups, setGroups] = useState<SiteGroup[]>([]);
  const [sites, setSites] = useState<SiteItem[]>([]);
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [prewarming, setPrewarming] = useState(false);
  const [note, setNote] = useState<{ tone: "ok" | "err" | "dim"; text: string } | null>(null);

  const loadSites = useCallback(async () => {
    setLoading(true);
    try {
      const r = await invoke<SitesResp>("resource_sites");
      setGroups(Array.isArray(r?.groups) ? r.groups : []);
      setSites(Array.isArray(r?.sites) ? r.sites : []);
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void loadSites();
  }, [loadSites]);

  const refreshRemote = async () => {
    if (refreshing) return;
    setRefreshing(true);
    setNote(null);
    try {
      const r = await invoke<SitesResp>("resource_sites_refresh");
      const g = Array.isArray(r?.groups) ? r.groups : [];
      const s = Array.isArray(r?.sites) ? r.sites : [];
      setGroups(g);
      setSites(s);
      setNote({ tone: "ok", text: `已同步最新站点表，共 ${s.length} 个站点` });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    } finally {
      setRefreshing(false);
    }
  };

  const prewarm = async () => {
    if (prewarming) return;
    setPrewarming(true);
    setNote(null);
    try {
      await invoke("resource_prewarm_sources");
      setNote({ tone: "ok", text: "网盘聚合搜索源预热完成" });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    } finally {
      setPrewarming(false);
    }
  };

  return (
    <div className="src-stack">
      <div className="src-bar">
        <span className="src-list-count">
          {loading ? "读取中…" : `已收录 ${sites.length} 个资源站点`}
        </span>
        <div className="src-tools">
          <button
            type="button"
            className="set-btn"
            disabled={prewarming}
            onClick={() => void prewarm()}
          >
            <IcoFlame size={13} strokeWidth={2} />
            {prewarming ? "预热中…" : "预热聚合搜索"}
          </button>
          <button
            type="button"
            className="set-btn primary"
            disabled={refreshing}
            onClick={() => void refreshRemote()}
          >
            <IcoRefresh size={13} strokeWidth={2} />
            {refreshing ? "同步中…" : "同步站点目录"}
          </button>
        </div>
      </div>

      <div className="set-group">
        {loading ? (
          <div className="src-empty">读取站点目录中…</div>
        ) : groups.length === 0 ? (
          <div className="src-empty">暂无资源站点数据</div>
        ) : (
          <div className="src-list">
            {groups.map((g) => {
              const count = sites.filter((s) => s.group === g.id).length;
              return (
                <div key={g.id} className="src-item">
                  <span className="src-item-name">{g.label}</span>
                  <span className="src-spacer" />
                  <span className="src-badge dim">{count} 个站点</span>
                </div>
              );
            })}
          </div>
        )}
      </div>

      {note && <div className={`src-alert ${note.tone}`}>{note.text}</div>}
    </div>
  );
}
