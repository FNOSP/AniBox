// components/detail/hooks/useDetailArtwork.ts —— 详情页艺术图偏好读取、保存与首页联动同步 Hook。

import { useCallback, useEffect, useRef, useState } from "react";
import { emit } from "@/platform/events";
import {
  artworkOwner,
  getArtworkRev,
  getCachedDetailArtwork,
  getPersistedDetailArtwork,
  readArtworkSources,
  readDetailArtwork,
  setDetailArtwork,
  type ArtworkRole,
  type ArtworkSources,
} from "../../../lib/detailArtwork";

export function useDetailArtwork({
  baseGuid,
  resolvedArtworkTmdbId,
  isSeries,
}: {
  baseGuid: string;
  resolvedArtworkTmdbId: number;
  isSeries: boolean;
}) {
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
  const [artworkTick, setArtworkTick] = useState(0);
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

  const bumpArtworkTick = useCallback(() => {
    setArtworkTick((n) => n + 1);
  }, []);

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
      setArtworkTick((t) => t + 1);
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
    [artworkOwnerStr, baseGuid, resolvedArtworkTmdbId, isSeries],
  );

  return {
    artworkOwnerStr,
    artworkPicks,
    artworkSettledOwner,
    artworkSources,
    artworkApplied,
    setArtworkApplied,
    bumpArtworkTick,
    saveArtwork,
  };
}
