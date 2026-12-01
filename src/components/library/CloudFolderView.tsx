/** [lc-2585] 网盘「未识别文件夹」的文件列表页。
 *
 *  用户要求「能识别就成剧，否则按目录」—— 这个页面就是「按目录」那半：
 *  刮不到 TMDB 的目录（安装包、电子书、杂项视频）保持原始目录的样子，
 *  一排文件列表，点哪个播哪个，不做任何归纳。
 *
 *  为什么独立文件：`CloudTitleDetail` 是「一部剧」的页面（海报 + 选集），
 *  语义完全不同，塞在一起会让两边都变复杂。
 */
import { useEffect, useMemo, useRef, useState } from "react";
import type { MediaItem } from "../../types";
import { fetchLibrary, playCloudFile, type CloudLibItem } from "../../lib/cloudLibrary";
import { parseCloudFolderGuid } from "../../lib/cloudAdapter";

const fmtSize = (n: number): string => {
  if (!n) return "";
  const u = ["B", "KB", "MB", "GB", "TB"];
  let i = 0;
  let v = n;
  while (v >= 1024 && i < u.length - 1) {
    v /= 1024;
    i++;
  }
  return `${v >= 100 || i === 0 ? Math.round(v) : v.toFixed(1)} ${u[i]}`;
};

export function CloudFolderView({
  base,
  rootName,
  onBack,
}: {
  base: MediaItem;
  /** 当前媒体根（限制只列这个库里的文件） */
  rootName?: string;
  onBack: () => void;
}) {
  const parsed = useMemo(() => parseCloudFolderGuid(base.guid), [base.guid]);
  const [files, setFiles] = useState<CloudLibItem[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [err, setErr] = useState("");
  const [playErr, setPlayErr] = useState("");
  const [playing, setPlaying] = useState<string>("");
  const seq = useRef(0);

  useEffect(() => {
    if (!parsed) {
      setErr("文件夹标识无效");
      setLoading(false);
      return;
    }
    const mine = ++seq.current;
    setLoading(true);
    setErr("");
    fetchLibrary(parsed.provider, rootName)
      .then((data) => {
        if (mine !== seq.current) return;
        // 只留这个目录下的文件（精确匹配 folderPath）
        const target = parsed.folderPath.replace(/\/+$/, "");
        const rows = data.items.filter((it) => (it.folderPath ?? "").replace(/\/+$/, "") === target);
        rows.sort((a, b) => a.name.localeCompare(b.name, undefined, { numeric: true }));
        setFiles(rows);
      })
      .catch((e) => {
        if (mine === seq.current) setErr(String(e));
      })
      .finally(() => {
        if (mine === seq.current) setLoading(false);
      });
  }, [parsed, rootName]);

  const play = async (f: CloudLibItem) => {
    if (!parsed) return;
    setPlayErr("");
    setPlaying(f.fileId);
    try {
      await playCloudFile(parsed.provider, f.fileId, f.name);
    } catch (e) {
      setPlayErr(String(e));
    } finally {
      setPlaying("");
    }
  };

  const title = useMemo(() => {
    if (!parsed) return base.title;
    const segs = parsed.folderPath.replace(/\/+$/, "").split("/").filter(Boolean);
    return segs[segs.length - 1] || base.title;
  }, [parsed, base.title]);

  return (
    <main className="content lib-root cloud-folder">
      <div className="page-head">
        <button className="back" onClick={onBack}>
          ‹
        </button>
        <h3>{title}</h3>
        {files && <span className="muted">{files.length} 个文件</span>}
      </div>
      {parsed && <div className="cloud-folder-path">{parsed.folderPath || "/"}</div>}
      {err && <div className="err">{err}</div>}
      {playErr && <div className="err">{playErr}</div>}
      {loading && <div className="empty">加载中…</div>}
      {!loading && !err && files && (
        <div className="cloud-folder-list">
          {files.map((f) => (
            <div key={f.fileId} className="cloud-folder-row">
              <span className="cloud-folder-name" title={f.name}>
                {f.name}
              </span>
              <span className="cloud-folder-size">{fmtSize(f.size)}</span>
              <button
                type="button"
                className="cloud-folder-play"
                disabled={playing === f.fileId}
                onClick={() => void play(f)}
              >
                {playing === f.fileId ? "打开中…" : "播放"}
              </button>
            </div>
          ))}
          {files.length === 0 && <div className="empty">这个目录下没有可播文件</div>}
        </div>
      )}
    </main>
  );
}
