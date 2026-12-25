import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { emit } from "@tauri-apps/api/event";
import {
  artworkOwner,
  artworkUrl,
  getArtworkRev,
  getCachedDetailArtwork,
  getPersistedDetailArtwork,
  readArtworkSources,
  readDetailArtwork,
  setDetailArtwork,
  type ArtworkRole,
  type ArtworkSources,
} from "../../lib/detailArtwork";
import { getCachedTmdbId } from "./detailVisualCache";
import type { ImagePools } from "./polaris/PolarisArtwork";

const artUrlOf = (p?: string | null) => {
  const v = String(p ?? "").trim();
  if (!v) return "";
  return artworkUrl(v) || v;
};

/**
 * 详情页艺术图偏好 Hook（海报 / 背景图 / 透明 Logo）：
 * 同步读取本会话与持久化镜像，后台核对磁盘真源，保存后广播 `artwork://prefs-changed` 同步首页轮播。
 */
export function useDetailArtwork({
  baseGuid,
  baseTmdbId,
  isSeries,
  tmdb,
  tmdbAnchorId,
  persistedTmdbId,
  artworkTick,
  bumpArtworkTick,
  movieStills,
}: {
  baseGuid: string;
  baseTmdbId?: number | string | null;
  isSeries: boolean;
  tmdb: Record<string, unknown> | null;
  tmdbAnchorId: string;
  persistedTmdbId?: number;
  artworkTick: number;
  bumpArtworkTick: () => void;
  movieStills: string[];
}) {
  const resolvedArtworkTmdbId =
    Number((tmdb ?? {}).tmdbId ?? 0) ||
    Number(tmdbAnchorId || 0) ||
    Number(baseTmdbId || 0) ||
    Number(persistedTmdbId || 0) ||
    getCachedTmdbId(baseGuid) ||
    0;

  const artworkOwnerStr = resolvedArtworkTmdbId
    ? artworkOwner(resolvedArtworkTmdbId, isSeries ? "tv" : "movie")
    : "";

  const [artworkPicks, setArtworkPicks] = useState<Partial<Record<ArtworkRole, string>>>(() =>
    artworkOwnerStr ? getPersistedDetailArtwork(artworkOwnerStr) ?? {} : {},
  );
  const [artworkSettledOwner, setArtworkSettledOwner] = useState<string>(() =>
    artworkOwnerStr && getPersistedDetailArtwork(artworkOwnerStr) !== undefined ? artworkOwnerStr : "",
  );
  const [artworkSources, setArtworkSources] = useState<ArtworkSources>(() =>
    artworkOwnerStr ? readArtworkSources(artworkOwnerStr) : {},
  );
  const [artworkApplied, setArtworkApplied] = useState<Partial<Record<ArtworkRole, string | null>>>({});

  const lastArtworkOwnerRef = useRef(artworkOwnerStr);
  useEffect(() => {
    if (lastArtworkOwnerRef.current !== artworkOwnerStr) {
      lastArtworkOwnerRef.current = artworkOwnerStr;
      setArtworkApplied({});
      if (!artworkOwnerStr) {
        setArtworkPicks({});
        setArtworkSources({});
        setArtworkSettledOwner("");
        return;
      }
      const persisted = getPersistedDetailArtwork(artworkOwnerStr);
      if (persisted !== undefined) {
        setArtworkPicks(persisted);
        setArtworkSettledOwner(artworkOwnerStr);
      } else {
        setArtworkPicks({});
        setArtworkSettledOwner("");
      }
      setArtworkSources(readArtworkSources(artworkOwnerStr));
    }
  }, [artworkOwnerStr]);

  useEffect(() => {
    if (!artworkOwnerStr) return;
    if (artworkTick === 0 && getCachedDetailArtwork(artworkOwnerStr) !== undefined) {
      setArtworkSettledOwner(artworkOwnerStr);
      return;
    }
    let alive = true;
    readDetailArtwork(artworkOwnerStr)
      .then((p) => {
        if (!alive) return;
        setArtworkPicks((prev) =>
          (prev.poster ?? "") === (p.poster ?? "") &&
          (prev.backdrop ?? "") === (p.backdrop ?? "") &&
          (prev.logo ?? "") === (p.logo ?? "")
            ? prev
            : p,
        );
        setArtworkSettledOwner(artworkOwnerStr);
      })
      .catch((e) => {
        console.warn("[detail:artwork:preferences]", e);
        if (!alive) return;
        setArtworkSettledOwner(artworkOwnerStr);
      });
    return () => {
      alive = false;
    };
  }, [artworkOwnerStr, artworkTick]);

  const saveArtwork = useCallback(
    async (role: ArtworkRole, src: string | null) => {
      if (!artworkOwnerStr) throw new Error("当前条目还没有 TMDB 匹配，无法保存图片偏好");
      const localPath = await setDetailArtwork(artworkOwnerStr, role, src);
      setArtworkPicks((prev) => {
        const next = { ...prev };
        if (localPath) next[role] = localPath;
        else delete next[role];
        return next;
      });
      setArtworkSources(readArtworkSources(artworkOwnerStr));
      bumpArtworkTick();
      void emit("artwork://prefs-changed", {
        owner: artworkOwnerStr,
        role,
        path: localPath || null,
        rev: localPath ? getArtworkRev(localPath) : 0,
        guid: baseGuid,
        tmdbId: resolvedArtworkTmdbId,
        mediaType: isSeries ? "tv" : "movie",
      });
      return localPath;
    },
    [artworkOwnerStr, baseGuid, resolvedArtworkTmdbId, isSeries, bumpArtworkTick],
  );

  const handleArtworkApplied = useCallback((role: ArtworkRole, path: string | null) => {
    setArtworkApplied((prev) => ({ ...prev, [role]: path }));
  }, []);

  const artworkImagePools: ImagePools = useMemo(() => {
    const ip = (tmdb ?? {}).imagePools as ImagePools | undefined;
    if (ip) return ip;
    const bd = Array.isArray((tmdb ?? {}).backdrops)
      ? ((tmdb ?? {}).backdrops as unknown[]).map((p) => String(p ?? "")).filter(Boolean)
      : [];
    return { artPool: bd.length > 0 ? bd : movieStills };
  }, [tmdb, movieStills]);

  const artworkDefaults: Partial<Record<ArtworkRole, string>> = useMemo(
    () => ({
      poster: String((tmdb ?? {}).heroPoster ?? "") || undefined,
      backdrop: String((tmdb ?? {}).heroBackdrop ?? "") || undefined,
      logo: String((tmdb ?? {}).titleLogo ?? "") || undefined,
    }),
    [tmdb],
  );

  const prefPoster = artUrlOf(
    artworkApplied.poster !== undefined ? artworkApplied.poster : artworkPicks.poster,
  );
  const prefBackdrop = artUrlOf(
    artworkApplied.backdrop !== undefined ? artworkApplied.backdrop : artworkPicks.backdrop,
  );
  const prefLogo = artUrlOf(
    artworkApplied.logo !== undefined ? artworkApplied.logo : artworkPicks.logo,
  );

  const classicArtworkConfig = useMemo(
    () => ({
      pools: artworkImagePools,
      picks: artworkPicks,
      pickedSources: artworkSources,
      defaults: artworkDefaults,
      onSave: saveArtwork,
      onApplied: handleArtworkApplied,
    }),
    [artworkImagePools, artworkPicks, artworkSources, artworkDefaults, saveArtwork, handleArtworkApplied],
  );

  return {
    artworkOwnerStr,
    artworkSettledOwner,
    artworkPicks,
    artworkSources,
    artworkImagePools,
    artworkDefaults,
    saveArtwork,
    handleArtworkApplied,
    classicArtworkConfig,
    prefPoster,
    prefBackdrop,
    prefLogo,
  };
}
