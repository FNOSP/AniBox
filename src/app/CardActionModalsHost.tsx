/* 全局卡片操作弹窗与基础浮层托管容器（从 App.tsx 抽离，弹窗状态变更不再触发主视图重渲染）。 */
import { lazy, Suspense, memo, useCallback, useState } from "react";
import { detectIsAnime } from "../components/detail/bgmMeta";
import type { DeleteMediaTarget } from "../components/common/DeleteMediaModal";
import type { MetaTarget } from "../components/detail/MetaEditModal";
import type { MetadataPickTarget } from "../components/common/MetadataPickerModal";
import type { MediaItem } from "../types";

const MetaEditModal = lazy(() =>
  import("../components/detail/MetaEditModal").then((m) => ({ default: m.MetaEditModal })),
);
const MetadataPickerModal = lazy(() =>
  import("../components/common/MetadataPickerModal").then((m) => ({
    default: m.MetadataPickerModal,
  })),
);
const RefreshMetaModal = lazy(() =>
  import("../components/common/CardActionModals").then((m) => ({ default: m.RefreshMetaModal })),
);
const UnscrapConfirmModal = lazy(() =>
  import("../components/common/CardActionModals").then((m) => ({ default: m.UnscrapConfirmModal })),
);
const DeleteMediaModal = lazy(() =>
  import("../components/common/DeleteMediaModal").then((m) => ({ default: m.DeleteMediaModal })),
);

export type CardActionHandlers = {
  onMatchMeta: (item: MediaItem) => void;
  onEditMeta: (item: MediaItem) => void;
  onRefreshMeta: (item: MediaItem) => void;
  onUnscrapMeta: (item: MediaItem) => void;
  onDeleteMedia: (target: DeleteMediaTarget) => void;
};

export function useCardActionModals() {
  const [posterMetaTarget, setPosterMetaTarget] = useState<MetaTarget | null>(null);
  const [posterPickTarget, setPosterPickTarget] = useState<MetadataPickTarget | null>(null);
  const [refreshMetaItem, setRefreshMetaItem] = useState<MediaItem | null>(null);
  const [unscrapTarget, setUnscrapTarget] = useState<MediaItem | null>(null);
  const [deleteTarget, setDeleteTarget] = useState<DeleteMediaTarget | null>(null);

  const onMatchMeta = useCallback((item: MediaItem) => {
    const isAnime = detectIsAnime(item as Record<string, unknown>, [], item);
    setPosterMetaTarget({
      guid: item.guid,
      title: item.title,
      type: item.type === "Movie" ? "Movie" : "TV",
      seriesGuid: String(item.series_guid || item.guid || "").trim(),
      initialTab: "match",
      isAnime,
    });
  }, []);

  const onEditMeta = useCallback((item: MediaItem) => {
    const isAnime = detectIsAnime(item as Record<string, unknown>, [], item);
    setPosterMetaTarget({
      guid: item.guid,
      title: item.title,
      type: item.type === "Movie" ? "Movie" : "TV",
      seriesGuid: String(item.series_guid || item.guid || "").trim(),
      initialTab: "edit",
      isAnime,
    });
  }, []);

  const onOpenLocalPicker = useCallback((item: MediaItem) => {
    const seriesGuid = String(item.series_guid || item.guid || "").trim();
    if (!seriesGuid) return;
    const isAnime = detectIsAnime(item as Record<string, unknown>, [], item) === true;
    setPosterPickTarget({
      seriesGuid,
      title: String(item.title || item.tv_title || "").trim(),
      mediaType: item.type === "Movie" ? "movie" : "tv",
      isAnime,
    });
  }, []);

  const onRefreshMeta = useCallback((item: MediaItem) => {
    setRefreshMetaItem(item);
  }, []);

  const onUnscrapMeta = useCallback((item: MediaItem) => {
    setUnscrapTarget(item);
  }, []);

  const onDeleteMedia = useCallback((target: DeleteMediaTarget) => {
    setDeleteTarget(target);
  }, []);

  return {
    state: {
      posterMetaTarget,
      setPosterMetaTarget,
      posterPickTarget,
      setPosterPickTarget,
      refreshMetaItem,
      setRefreshMetaItem,
      unscrapTarget,
      setUnscrapTarget,
      deleteTarget,
      setDeleteTarget,
      onOpenLocalPicker,
    },
    handlers: {
      onMatchMeta,
      onEditMeta,
      onRefreshMeta,
      onUnscrapMeta,
      onDeleteMedia,
    } as CardActionHandlers,
  };
}

export const CardActionModalsHost = memo(function CardActionModalsHost({
  state,
  onRefresh,
  onRemoveContinue,
}: {
  state: ReturnType<typeof useCardActionModals>["state"];
  onRefresh: () => void;
  onRemoveContinue: (guid: string, playGuid: string) => void;
}) {
  const {
    posterMetaTarget,
    setPosterMetaTarget,
    posterPickTarget,
    setPosterPickTarget,
    refreshMetaItem,
    setRefreshMetaItem,
    unscrapTarget,
    setUnscrapTarget,
    deleteTarget,
    setDeleteTarget,
    onOpenLocalPicker,
  } = state;

  if (
    !posterMetaTarget &&
    !posterPickTarget &&
    !refreshMetaItem &&
    !unscrapTarget &&
    !deleteTarget
  ) {
    return null;
  }

  return (
    <Suspense fallback={null}>
      {posterMetaTarget && (
        <MetaEditModal
          target={posterMetaTarget}
          onClose={() => setPosterMetaTarget(null)}
          onDone={() => {
            setPosterMetaTarget(null);
            onRefresh();
          }}
        />
      )}
      {posterPickTarget && (
        <MetadataPickerModal
          target={posterPickTarget}
          onClose={() => setPosterPickTarget(null)}
          onDone={() => {
            setPosterPickTarget(null);
            onRefresh();
          }}
        />
      )}
      {refreshMetaItem && (
        <RefreshMetaModal
          item={refreshMetaItem}
          onClose={() => setRefreshMetaItem(null)}
          onDone={() => {
            setRefreshMetaItem(null);
            onRefresh();
          }}
          onOpenLocalPicker={onOpenLocalPicker}
        />
      )}
      {unscrapTarget && (
        <UnscrapConfirmModal
          item={unscrapTarget}
          onClose={() => setUnscrapTarget(null)}
          onDone={() => {
            setUnscrapTarget(null);
            onRefresh();
          }}
        />
      )}
      {deleteTarget && (
        <DeleteMediaModal
          target={deleteTarget}
          onClose={() => setDeleteTarget(null)}
          onDeleted={(deletedGuid) => {
            setDeleteTarget(null);
            onRemoveContinue(deletedGuid, deletedGuid);
            onRefresh();
          }}
        />
      )}
    </Suspense>
  );
});
