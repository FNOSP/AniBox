import { useEffect, useMemo } from "react";
import { createPortal } from "react-dom";
import { X as IcoXL } from "@/components/icons";
import { MetaEditModal, type MetaTarget } from "./MetaEditModal";
import { ManageVersionsModal, type ManageVersionsTarget } from "../common/ManageVersionsModal";
import { DeleteMediaModal, type DeleteMediaTarget } from "../common/DeleteMediaModal";
import { RefreshMetaModal, UnscrapConfirmModal } from "../common/CardActionModals";
import { SubtitlePickerModal } from "../common/SubtitlePickerModal";
import { BgmMatchModal } from "./BgmMatchModal";
import { tmdbImg } from "../../lib/images";
import { versionLabels } from "./episodeUtils";
import type { BgmMatch, MediaItem, MediaVersion } from "../../types";

export interface VersionPickerState {
  guid: string;
  label: string;
  versions: MediaVersion[];
  selected: string;
}

export function DetailModalsHost({
  title,
  fallbackTitle,
  originalTitle,
  multiSeason,
  seasonNo,
  bgmCacheKey,
  ratingSubjectId,
  versionPicker,
  onCloseVersionPicker,
  onPickVersion,
  zoom,
  onCloseZoom,
  metaTarget,
  onSetMetaTarget,
  epVersionsTarget,
  onCloseEpVersions,
  epUnscrapItem,
  onCloseEpUnscrap,
  epRefreshItem,
  onCloseEpRefresh,
  epDeleteTarget,
  onCloseEpDelete,
  subPickerOpen,
  onCloseSubPicker,
  bgmPickerOpen,
  onCloseBgmPicker,
  onApplyManualBgm,
  onRefreshAll,
}: {
  title: string;
  fallbackTitle: string;
  originalTitle: string;
  multiSeason: boolean;
  seasonNo: number;
  bgmCacheKey: string;
  ratingSubjectId: number | null;
  versionPicker: VersionPickerState | null;
  onCloseVersionPicker: () => void;
  onPickVersion: (guid: string, mediaGuid: string) => void;
  zoom: string;
  onCloseZoom: () => void;
  metaTarget: MetaTarget | null;
  onSetMetaTarget: (target: MetaTarget | null) => void;
  epVersionsTarget: ManageVersionsTarget | null;
  onCloseEpVersions: () => void;
  epUnscrapItem: MediaItem | null;
  onCloseEpUnscrap: () => void;
  epRefreshItem: MediaItem | null;
  onCloseEpRefresh: () => void;
  epDeleteTarget: DeleteMediaTarget | null;
  onCloseEpDelete: () => void;
  subPickerOpen: boolean;
  onCloseSubPicker: () => void;
  bgmPickerOpen: boolean;
  onCloseBgmPicker: () => void;
  onApplyManualBgm: (next: BgmMatch | null, action: "override" | "clear" | "disable") => void;
  onRefreshAll: () => void;
}) {
  // 补齐 versionPicker 与剧照 zoom 放大层的 Esc 快捷键关闭
  useEffect(() => {
    if (!versionPicker && !zoom) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== "Escape") return;
      if (zoom) onCloseZoom();
      else if (versionPicker) onCloseVersionPicker();
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [versionPicker, zoom, onCloseZoom, onCloseVersionPicker]);

  const pickerLabels = useMemo(
    () => (versionPicker ? versionLabels(versionPicker.versions) : []),
    [versionPicker],
  );

  return (
    <>
      {versionPicker &&
        createPortal(
          <div className="ddet-mask" onClick={onCloseVersionPicker}>
            <div className="sum-modal version-picker" onClick={(e) => e.stopPropagation()}>
              <div className="sum-modal-h">
                <h3>选择版本{versionPicker.label ? ` · ${versionPicker.label}` : ""}</h3>
                <button
                  className="ddet-close sum-modal-x"
                  title="关闭（Esc）"
                  onClick={onCloseVersionPicker}
                >
                  <IcoXL size={15} strokeWidth={1.8} />
                </button>
              </div>
              <div className="sum-modal-b">
                <div className="dv2e-versions version-picker-boxes" role="group" aria-label="选择版本">
                  {versionPicker.versions.map((v, i) => {
                    const label = pickerLabels[i];
                    return (
                      <button
                        key={v.media_guid}
                        type="button"
                        className={`dv2e-version${v.media_guid === versionPicker.selected ? " active" : ""}`}
                        title={label}
                        aria-pressed={v.media_guid === versionPicker.selected}
                        onClick={() => onPickVersion(versionPicker.guid, v.media_guid)}
                      >
                        <span className="dv2e-version-label">{label}</span>
                        {(v.width ?? 0) > 0 && (v.height ?? 0) > 0 && (
                          <span className="dv2e-version-sub">
                            {v.width}×{v.height}
                            {(v.bit_depth ?? 0) > 0 ? ` · ${v.bit_depth}bit` : ""}
                            {v.codec_name ? ` · ${v.codec_name}` : ""}
                          </span>
                        )}
                      </button>
                    );
                  })}
                </div>
              </div>
            </div>
          </div>,
          document.body,
        )}

      {zoom &&
        createPortal(
          <div className="ddet-mask zoom-mask" onClick={onCloseZoom}>
            <img className="zoom-img" src={tmdbImg(zoom, "original")} alt="" />
          </div>,
          document.body,
        )}

      {metaTarget && (
        <MetaEditModal
          target={metaTarget}
          onClose={() => onSetMetaTarget(null)}
          onDone={onRefreshAll}
        />
      )}

      {epVersionsTarget && (
        <ManageVersionsModal
          target={epVersionsTarget}
          onClose={onCloseEpVersions}
          onChanged={onRefreshAll}
          onRematchSelected={(mediaGuids) => {
            const t = epVersionsTarget;
            onCloseEpVersions();
            onSetMetaTarget({
              guid: t.guid,
              title: t.subtitle ? `${t.subtitle}（已选 ${mediaGuids.length} 个版本）` : t.title,
              type: t.type,
              seriesGuid: t.seriesGuid,
              seriesTitle: t.seriesTitle,
              seasonNumber: t.seasonNumber,
              episodeNumber: t.episodeNumber,
              isEpisode: t.isEpisode,
              initialTab: "match",
              isAnime: t.isAnime,
              mediaGuids,
            });
          }}
        />
      )}

      {epUnscrapItem && (
        <UnscrapConfirmModal
          item={epUnscrapItem}
          onClose={onCloseEpUnscrap}
          onDone={onRefreshAll}
        />
      )}

      {epRefreshItem && (
        <RefreshMetaModal
          item={epRefreshItem}
          onClose={onCloseEpRefresh}
          onDone={onRefreshAll}
        />
      )}

      {epDeleteTarget && (
        <DeleteMediaModal
          target={epDeleteTarget}
          onClose={onCloseEpDelete}
          onDeleted={onRefreshAll}
        />
      )}

      {subPickerOpen && (
        <SubtitlePickerModal
          defaultQuery={title || fallbackTitle}
          onClose={onCloseSubPicker}
        />
      )}

      <BgmMatchModal
        open={bgmPickerOpen}
        cacheKey={bgmCacheKey}
        defaultQuery={
          multiSeason && seasonNo > 1
            ? `${title || fallbackTitle} 第 ${seasonNo} 季`
            : title || fallbackTitle
        }
        originalTitle={originalTitle || undefined}
        currentSubjectId={ratingSubjectId}
        onClose={onCloseBgmPicker}
        onApplied={onApplyManualBgm}
      />
    </>
  );
}
