import {
  FileVideo as IcoVideoL,
  Folder as IcoFolderL,
  Pencil as IcoRenameL,
} from "@/components/icons";
import { tmdbImg } from "../../lib/images";
import { PlayGlyph } from "../common/PlayGlyph";
import {
  fmtSize,
  RENAMEABLE,
  type CloudLibItem,
  type Crumb,
  type Entry,
  type LibGroup,
} from "./cloudTypes";

export function CloudFileBrowser({
  active,
  isWebdav,
  isMediaServer,
  mode,
  crumbs,
  items,
  cursor,
  loading,
  renaming,
  setRenaming,
  onJumpCrumb,
  onOpenDir,
  onSubmitRename,
  onPlay,
  onLoadMore,
}: {
  active: string;
  isWebdav: boolean;
  isMediaServer: boolean;
  mode: string;
  crumbs: Crumb[];
  items: Entry[];
  cursor: string;
  loading: boolean;
  renaming: { id: string; value: string } | null;
  setRenaming: (v: { id: string; value: string } | null) => void;
  onJumpCrumb: (idx: number) => void;
  onOpenDir: (e: Entry) => void;
  onSubmitRename: (e: Entry) => void | Promise<void>;
  onPlay: (e: Entry) => void | Promise<void>;
  onLoadMore: () => void;
}) {
  return (
    <>
      <div className="c115-crumbs">
        {crumbs.map((c, i) => (
          <span key={`${c.fid}-${i}`} className="c115-crumb">
            {i > 0 && <span className="c115-sep">/</span>}
            <button type="button" onClick={() => onJumpCrumb(i)}>
              {c.name}
            </button>
          </span>
        ))}
      </div>
      <div className="c115-grid">
        {items.map((e) => (
          <div
            key={`${e.fileId}-${e.name}`}
            className={`c115-item${e.isDir ? " dir" : ""}`}
            onClick={() => (e.isDir ? onOpenDir(e) : undefined)}
          >
            <span className={`c115-ico ${e.kind}`}>
              {e.isDir ? (
                <IcoFolderL size={15} strokeWidth={1.8} />
              ) : (
                <IcoVideoL size={15} strokeWidth={1.8} />
              )}
            </span>
            {renaming?.id === e.fileId ? (
              <input
                className="c115-rename"
                autoFocus
                value={renaming.value}
                onClick={(ev) => ev.stopPropagation()}
                onChange={(ev) => setRenaming({ id: e.fileId, value: ev.target.value })}
                onKeyDown={(ev) => {
                  if (ev.key === "Enter") void onSubmitRename(e);
                  if (ev.key === "Escape") setRenaming(null);
                }}
                onBlur={() => void onSubmitRename(e)}
              />
            ) : (
              <span className="c115-name" title={e.name}>
                {e.name}
              </span>
            )}
            <span className="c115-size">{fmtSize(e.size)}</span>
            {!isWebdav && RENAMEABLE.has(active) && !e.isDir && renaming?.id !== e.fileId && (
              <button
                className="c115-play ghost"
                title="重命名"
                onClick={(ev) => {
                  ev.stopPropagation();
                  setRenaming({ id: e.fileId, value: e.name });
                }}
              >
                <IcoRenameL size={12} strokeWidth={2} />
              </button>
            )}
            {!e.isDir && e.kind !== "other" && e.kind !== "sub" && (
              <button
                className="c115-play pl-circle pl-xs on-surface"
                title={
                  mode === "server"
                    ? "服务端转码播放"
                    : mode === "local"
                      ? "本地 ffmpeg 转码播放"
                      : "直链播放（过期自动续链）"
                }
                onClick={(ev) => {
                  ev.stopPropagation();
                  void onPlay(e);
                }}
              >
                <PlayGlyph size={11} />
              </button>
            )}
          </div>
        ))}
      </div>
      {loading && <div className="c115-loading">加载中…</div>}
      {!loading && items.length === 0 && (
        <div className="c115-empty">
          <IcoFolderL size={34} strokeWidth={1.4} />
          <p>空目录（或没有可播放的媒体文件）</p>
        </div>
      )}
      {cursor && !loading && !isWebdav && !isMediaServer && (
        <button className="c115-more" onClick={onLoadMore}>
          加载更多
        </button>
      )}
    </>
  );
}

/** [lc-1892] 内联媒体库分组兜底视图 */
export function CloudInlineLibraryView({
  groups,
  onExit,
  onPlayLib,
}: {
  groups: LibGroup[] | null;
  onExit: () => void;
  onPlayLib: (f: CloudLibItem) => void | Promise<void>;
}) {
  return (
    <>
      <div className="c115-crumbs">
        <span className="c115-crumb">
          <button type="button" onClick={onExit}>
            ‹ 返回文件浏览
          </button>
        </span>
        <span className="c115-crumb">媒体库 · {groups?.length ?? 0} 部</span>
      </div>
      <div className="c115-grid">
        {(groups || []).map((g) => (
          <div
            key={g.key}
            className="c115-item"
            onClick={() => g.files[0] && void onPlayLib(g.files[0])}
          >
            {g.meta?.poster ? (
              <img
                className="c115-libposter"
                src={tmdbImg(g.meta.poster, "w185")}
                alt=""
                loading="lazy"
              />
            ) : (
              <span className={`c115-ico ${g.files[0]?.kind === "episode" ? "video" : "other"}`}>
                <IcoVideoL size={15} strokeWidth={1.8} />
              </span>
            )}
            <span className="c115-name" title={g.title}>
              {g.title}
              {g.year ? ` (${g.year})` : ""}
            </span>
            <span className="c115-size">
              {g.files[0]?.kind === "episode"
                ? `S${g.files[0].season || 1} · ${g.files.length} 集`
                : "电影"}
            </span>
            <button
              className="c115-play pl-circle pl-xs on-surface"
              title="播放（直链自动续签）"
              onClick={(ev) => {
                ev.stopPropagation();
                if (g.files[0]) void onPlayLib(g.files[0]);
              }}
            >
              <PlayGlyph size={11} />
            </button>
          </div>
        ))}
      </div>
      {groups && groups.length === 0 && (
        <div className="c115-empty">
          <IcoFolderL size={34} strokeWidth={1.4} />
          <p>还没有入库 —— 进到媒体目录点「加入媒体库」扫描</p>
        </div>
      )}
    </>
  );
}
