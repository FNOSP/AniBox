/* Trakt 观看历史与时长排行弹窗（个人数据面板与追剧页共用） */
import { useEffect, useState } from "react";
import { X as IcoX } from "@/components/icons";
import { fetchTraktWatchHistory, type TraktWatchHistorySummary } from "../../../lib/trakt";

export function TraktHistoryModal({ onClose }: { onClose: () => void }) {
  const [busy, setBusy] = useState(true);
  const [data, setData] = useState<TraktWatchHistorySummary | null>(null);
  const [err, setErr] = useState("");

  useEffect(() => {
    let alive = true;
    setBusy(true);
    setErr("");
    fetchTraktWatchHistory(false)
      .then((res) => {
        if (alive) setData(res);
      })
      .catch((e) => {
        if (alive) setErr(String(e));
      })
      .finally(() => {
        if (alive) setBusy(false);
      });
    return () => {
      alive = false;
    };
  }, []);

  return (
    <div className="dhub-modal-mask" onClick={(e) => e.target === e.currentTarget && onClose()}>
      <div className="dhub-modal dhub-modal-wide" role="dialog" aria-modal="true" aria-label="Trakt 观看历史">
        <div className="dhub-modal-hd">
          <h3>Trakt 观看历史统计</h3>
          <button type="button" className="dhub-icon-btn" onClick={onClose} aria-label="关闭">
            <IcoX size={16} />
          </button>
        </div>
        <div className="dhub-modal-body">
          {busy && !data && <div className="empty">正在统计观看记录…</div>}
          {err && <div className="set-warn cv2-warn">{err}</div>}
          {data && (
            <>
              <div className="dhub-kpis dhub-kpis-4">
                <div className="dhub-kpi">
                  <b>{(data.totalMinutes / 60).toFixed(1)}</b>
                  <span>估算小时</span>
                </div>
                <div className="dhub-kpi">
                  <b>{data.movies}</b>
                  <span>电影次数</span>
                </div>
                <div className="dhub-kpi">
                  <b>{data.episodes}</b>
                  <span>剧集集数</span>
                </div>
                <div className="dhub-kpi">
                  <b>{data.activeDays}</b>
                  <span>活跃天数</span>
                </div>
              </div>
              <div className="dhub-trakt-toplist">
                {data.topTitles.map((t, idx) => (
                  <div key={`${t.title}-${idx}`} className="dhub-trakt-toprow">
                    <span className="dhub-trakt-toprk">{idx + 1}</span>
                    <span className="dhub-trakt-topt">{t.title}</span>
                    <span className="dhub-trakt-topm">
                      {t.plays} 次 {t.minutes > 0 ? `${Math.round(t.minutes / 60)} 小时` : ""}
                    </span>
                  </div>
                ))}
                {data.topTitles.length === 0 && <div className="empty">暂无观看记录</div>}
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
