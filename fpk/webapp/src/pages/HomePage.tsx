// pages/HomePage.tsx —— 首页容器（页面域数据编排）。
// 数据编排照桌面 App.tsx loadHome（lib.rs 命令形状）：媒体库 / 继续观看 / 轮播 /
// 各库第一页横排 / 轮播详情补齐（TMDB 高清横图 + logo + 标签行）。命令全走 platform invoke。
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "../platform";
import { listen } from "../platform/events";
import { HomeView } from "../components/home/HomeView";
import { HomeSkeleton } from "../components/home/HomeSkeleton";
import { fetchLibPage } from "../lib/api";
import { pickImgStr, pickLargestImg } from "../lib/images";
import { pick } from "../lib/format";
import { tmdbImg } from "../lib/images";
import { tmdbHeroMeta, MAX_GENRES, type HeroMeta } from "../lib/heroMeta";
import type { AppSettings, Lib, MediaItem, PersonTarget, PlayTarget } from "../types";

export function HomePage({
  libs,
  settings,
  reportErr,
  onOpenItem,
  onOpenLib,
  onPlay,
  onOpenPerson,
  onOpenSettings,
  onLoadLibs,
}: {
  libs: Lib[];
  settings: AppSettings;
  reportErr: (e: unknown, ctx?: string) => void;
  onOpenItem: (item: MediaItem) => void;
  onOpenLib: (lib: Lib) => void;
  onPlay: (t: PlayTarget) => void;
  onOpenPerson: (t: PersonTarget) => void;
  onOpenSettings: () => void;
  onLoadLibs: () => Promise<Lib[]>;
}) {
  const [continueList, setContinueList] = useState<any[]>([]);
  const [carousel, setCarousel] = useState<MediaItem[]>([]);
  const [carouselBds, setCarouselBds] = useState<Record<string, string>>({});
  const [carouselLogos, setCarouselLogos] = useState<Record<string, string>>({});
  const [carouselMeta, setCarouselMeta] = useState<Record<string, HeroMeta>>({});
  const [libRows, setLibRows] = useState<{ lib: Lib; items: MediaItem[]; total: number }[]>([]);
  const [hiddenLibs, setHiddenLibs] = useState<string[]>(() => {
    try {
      const v = JSON.parse(localStorage.getItem("fntv-hidden-libs") || "[]");
      return Array.isArray(v) ? v.filter((x) => typeof x === "string") : [];
    } catch {
      return [];
    }
  });
  const [loaded, setLoaded] = useState(false);
  const loadedOnce = useRef(false);

  const toggleHiddenLib = useCallback((guid: string) => {
    setHiddenLibs((prev) => {
      const next = prev.includes(guid) ? prev.filter((g) => g !== guid) : [...prev, guid];
      try {
        localStorage.setItem("fntv-hidden-libs", JSON.stringify(next));
      } catch {
        /* ignore */
      }
      return next;
    });
  }, []);

  const loadHome = useCallback(async () => {
    setLoaded(false);
    try {
      const libData = await onLoadLibs();
      const libsArr = Array.isArray(libData) ? libData : [];
      const [cont, car] = await Promise.all([
        invoke<any>("get_continue_watching").catch(() => null),
        invoke<any>("get_carousel_items").catch(() => null),
      ]);
      const contArr = Array.isArray(cont?.data) ? cont.data : Array.isArray(cont) ? cont : [];
      const carList = ((car?.data?.list ?? car?.list ?? []) as MediaItem[])
        .filter((it: any) => it && it.guid && it.title)
        .slice(0, 8);
      setContinueList(contArr);
      setCarousel(carList);
      setCarouselMeta({});
      setLibRows(libsArr.map((l) => ({ lib: l, items: [], total: 0 })));

      // 轮播条目详情补齐：横版主图（飞牛兜底）+ 透明 logo + 简介/评分/年份回填 + TMDB 高清图
      void Promise.allSettled(
        carList.map((it: any) => invoke<any>("get_item_detail", { guid: it.guid })),
      ).then((rs) => {
        const map: Record<string, string> = {};
        const lmap: Record<string, string> = {};
        const enrich: Record<string, Partial<MediaItem>> = {};
        const fb: { guid: string; arg: Record<string, unknown> }[] = [];
        rs.forEach((r, i) => {
          if (r.status !== "fulfilled") return;
          const d = r.value?.data ?? r.value;
          if (!d) return;
          const bd = pickLargestImg(d.backdrops) || pickImgStr(d, ["backdrops", "backdrop"]);
          if (bd) map[carList[i].guid] = bd;
          const str = (v: unknown): string => (v == null ? "" : String(v).trim());
          const trim = str(pick(d, ["trim_id", "trimId"]));
          const directTmdb = str(pick(d, ["tmdbId", "tmdb_id"]));
          let tmdbId = /^\d+$/.test(directTmdb) ? directTmdb : "";
          if (!tmdbId) {
            const m = /^(?:tm)(\d+)$/i.exec(trim);
            if (m) tmdbId = m[1];
            else if (/^\d+$/.test(trim)) tmdbId = trim;
          }
          const imdbId = str(pick(d, ["imdb_id", "imdbId"])) || (/^tt\d+$/i.test(trim) ? trim.toLowerCase() : "");
          fb.push({
            guid: carList[i].guid,
            arg: {
              title: String(pick(d, ["tvTitle", "title"]) ?? carList[i].title),
              year: String(carList[i].release_date || carList[i].air_date || "").slice(0, 4),
              mediaType: (carList[i].type || "").toLowerCase() === "movie" ? "movie" : "tv",
              trimId: trim || undefined,
              tmdbId: tmdbId || undefined,
              imdbId: imdbId || undefined,
            },
          });
          const lg = pickImgStr(d, ["logos", "logo"]);
          if (lg) lmap[carList[i].guid] = lg;
          const ov = pick(d, ["overview"]);
          const va = pick(d, ["vote_average"]);
          const rd = pick(d, ["release_date", "air_date"]);
          const patch: Partial<MediaItem> = {};
          if (ov && !carList[i].overview) patch.overview = String(ov);
          if (va && (!carList[i].vote_average || carList[i].vote_average === "0")) patch.vote_average = String(va);
          if (rd && !carList[i].release_date) patch.release_date = String(rd);
          if (Object.keys(patch).length) enrich[carList[i].guid] = patch;
        });
        setCarouselBds(map);
        setCarouselLogos(lmap);
        if (Object.keys(enrich).length) {
          setCarousel((prev) => prev.map((it) => (enrich[it.guid] ? { ...it, ...enrich[it.guid] } : it)));
        }
        // TMDB 高清横图 / 标题 logo / 标签行（锚点优先，失败保留飞牛图）
        void Promise.allSettled(
          fb.map(({ guid, arg }) =>
            invoke<any>("tmdb:show", arg).then((d) => ({
              guid,
              path: String(d?.heroBackdrop ?? ""),
              logo: String(d?.titleLogo ?? ""),
              logoAlt: String(d?.titleLogoAlt ?? ""),
              meta: tmdbHeroMeta(d),
            })),
          ),
        ).then((trs) => {
          const hi: Record<string, string> = {};
          const logos: Record<string, string> = {};
          const metas: Record<string, HeroMeta> = {};
          for (const t of trs) {
            if (t.status !== "fulfilled") continue;
            if (t.value.path) hi[t.value.guid] = t.value.path;
            const lg = t.value.logo || t.value.logoAlt;
            if (lg) logos[t.value.guid] = lg;
            if (Object.keys(t.value.meta).length) metas[t.value.guid] = t.value.meta;
          }
          if (Object.keys(metas).length) setCarouselMeta((prev) => ({ ...prev, ...metas }));
          if (Object.keys(hi).length) {
            setCarouselBds((prev) => {
              const next = { ...prev };
              for (const [guid, path] of Object.entries(hi)) next[guid] = tmdbImg(path, "original");
              return next;
            });
          }
          if (Object.keys(logos).length) {
            setCarouselLogos((prev) => {
              const next = { ...prev };
              for (const [guid, path] of Object.entries(logos)) next[guid] = tmdbImg(path, "w500");
              return next;
            });
          }
        });
      });

      // 每个库的第一页（并行）
      libsArr.forEach((lib, idx) => {
        fetchLibPage(lib.guid, null, 1)
          .then(({ list, total }) => {
            setLibRows((rows) => {
              const next = [...rows];
              if (next[idx]) next[idx] = { lib, items: list, total };
              return next;
            });
          })
          .catch((e) => reportErr(e, `加载媒体库「${lib.title}」失败`));
      });
    } catch (e) {
      reportErr(e);
    } finally {
      setLoaded(true);
    }
  }, [onLoadLibs, reportErr]);

  useEffect(() => {
    if (loadedOnce.current) return;
    loadedOnce.current = true;
    void loadHome();
  }, [loadHome]);

  // 「继续观看」刷新信号（播放器上报后 1.2s 防抖重拉，照桌面语义）
  useEffect(() => {
    const un1 = listen("watch-progress", () => {
      window.setTimeout(() => {
        invoke<any>("get_continue_watching")
          .then((c) => {
            const arr = Array.isArray(c?.data) ? c.data : Array.isArray(c) ? c : [];
            setContinueList(arr);
          })
          .catch(() => {});
      }, 1200);
    });
    return () => {
      un1.then((f) => f()).catch(() => {});
    };
  }, []);

  if (!loaded && carousel.length === 0 && libRows.every((r) => r.items.length === 0)) {
    return <HomeSkeleton />;
  }

  return (
    <HomeView
      libs={libs}
      hiddenLibs={hiddenLibs}
      onToggleHiddenLib={toggleHiddenLib}
      continueList={continueList as any}
      carousel={carousel}
      carouselBds={carouselBds}
      carouselLogos={carouselLogos}
      carouselMeta={carouselMeta}
      carouselLogoOn={settings.carouselLogo !== false}
      carouselStyle={settings.carouselStyle === "spotlight" ? "spotlight" : "misty"}
      launchPage={settings.launchPage === "discover" ? "home" : (settings.launchPage as any) ?? "home"}
      libRows={libRows}
      onOpenLib={onOpenLib}
      onOpenFolder={(lib, folder) => onOpenLib(lib)}
      onPlay={onPlay as any}
      onOpenItem={onOpenItem}
    />
  );
}
