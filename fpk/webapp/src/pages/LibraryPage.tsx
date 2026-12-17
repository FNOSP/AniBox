// pages/LibraryPage.tsx —— 媒体库页容器（页面域）。
// 优先使用壳层传入的 activeLib + initialFolder，兜底从 location.hash（#lib/<guid>）解析；
// 通过 key 绑定库与起始文件夹，切库或从首页进入子文件夹时干净挂载 LibView，不再重复拉取库根。
import { useMemo } from "react";
import { LibView } from "../components/library/LibView";
import type { DeleteMediaTarget } from "../components/common/DeleteMediaModal";
import type { Lib, MediaItem, PersonTarget, PlayTarget } from "../types";

export function LibraryPage({
  libs,
  activeLib: activeLibProp,
  initialFolder,
  onBackHome,
  onOpenItem,
  onMatchMeta,
  onUnscrapMeta,
  onEditMeta,
  onRefreshMeta,
  onDeleteMedia,
}: {
  libs: Lib[];
  activeLib?: Lib | null;
  initialFolder?: MediaItem | null;
  onBackHome?: () => void;
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (item: MediaItem) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenPerson: (t: PersonTarget) => void;
  onMatchMeta?: (item: MediaItem) => void;
  onUnscrapMeta?: (item: MediaItem) => void;
  onEditMeta?: (item: MediaItem) => void;
  onRefreshMeta?: (item: MediaItem) => void;
  onDeleteMedia?: (target: DeleteMediaTarget) => void;
}) {
  const hashGuid = (() => {
    const m = /^#lib\/(.+)$/.exec(location.hash);
    return m ? m[1] : "";
  })();

  const activeLib = useMemo(
    () => activeLibProp ?? libs.find((l) => l.guid === hashGuid) ?? libs[0] ?? null,
    [activeLibProp, libs, hashGuid],
  );

  if (!activeLib) {
    return <div className="page-empty">没有可浏览的媒体库</div>;
  }

  return (
    <LibView
      key={`${activeLib.guid}:${initialFolder?.guid ?? ""}`}
      lib={activeLib}
      initialFolder={initialFolder ?? null}
      onBackHome={
        onBackHome ??
        (() => {
          location.hash = "#home";
        })
      }
      onOpenItem={onOpenItem as any}
      onMatchMeta={onMatchMeta}
      onUnscrapMeta={onUnscrapMeta}
      onEditMeta={onEditMeta}
      onRefreshMeta={onRefreshMeta}
      onDeleteMedia={onDeleteMedia}
    />
  );
}
