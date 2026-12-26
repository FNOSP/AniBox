// platform/desktopCmds.ts —— 桌面命令族 / 社区命令族 / 观影台账 / 评分 / 杂项与裁剪白名单。

import { emitLocal } from "./events";
import { apiGet, apiPost } from "./http";

const DESKTOP_CMDS = new Set([
  "iptv_channels_get", "iptv_sources_test",
  "feedback_submit", "feedback_list", "feedback_thread", "feedback_reply",
  "feedback_submit_v2", "feedback_mine_v2", "feedback_thread_v2", "feedback_reply_v2",
  "feedback_log_info", "feedback_read_log", "feedback_diagnostics",
  "usage_stats_get", "usage_stats_set",
  "tmdb_credits", "tmdb_person", "match_library_works", "tmdb_season_stills", "tmdb_rating_details",
  "metadata_search", "metadata_get_override", "metadata_set_override", "metadata_clear_override",
  "subtitle_search",
  "danmaku_detail_summary",
  "bgm_search", "bgm_match_override", "bgm_match_clear",
  "read_detail_artwork", "read_detail_artwork_batch", "set_detail_artwork",
  "tvbox_import",
]);

const DESKTOP_ARG_WRAP = new Set([
  "tmdb_credits", "tmdb_person", "match_library_works", "bgm_person", "bgm_person_works",
]);

const COMMUNITY_V1_CMDS = new Set([
  "community_status",
  "community_list",
  "community_post",
  "community_delete",
  "community_mine",
]);

const NOT_SUPPORTED = new Set([
  "set_acrylic_tint", "play-movie", "external-play", "pause", "media:control",
  "mpv_input", "detect_mpv_local", "validate_mpv_local_path", "detect_potplayer",
  "validate_potplayer_path", "shader_settings_get", "shader_settings_set",
  "shader_switch_toggle", "open_path", "set_autostart", "resolve_close",
  "settings:pick-login-bg", "settings:pick-mpv-path", "settings:pick-pot-path",
  "settings:verify-unlock-code", "settings:check-patch", "settings:apply-patch",
  "settings:apply-test-patch", "settings:rollback-patch", "settings:list-test-patches",
  "gamepad_status", "gamepad_detect", "update_check", "update_download",
  "update_install", "patch_check", "patch_apply", "patch_rollback",
]);

export async function handleDesktopAndMiscCmd(
  cmd: string,
  args: any,
): Promise<{ handled: boolean; value?: any }> {
  // 我的评分（服务端按用户隔离 + localStorage 镜像）
  if (cmd === "get_my_rating") {
    const { fetchMyRating } = await import("./watchHistory");
    return { handled: true, value: await fetchMyRating(String(args?.key ?? "")) };
  }
  if (cmd === "set_my_rating") {
    const { saveMyRatingRemote } = await import("./watchHistory");
    const key = String(args?.key ?? "");
    const score = Math.max(0, Math.min(5, Number(args?.score) || 0));
    const review = String(args?.review ?? "");
    const res = await saveMyRatingRemote(key, score, review);
    emitLocal("my-rating-updated", { key });
    return { handled: true, value: res };
  }

  // 社区图片管线（浏览器端 canvas 压缩 + 内存暂存）
  if (cmd === "community_prepare_image") {
    const { communityPrepareUpload, communityStageUpload } = await import("./communityImage");
    const file: File | undefined = args?.file ?? args?.path;
    if (!(file instanceof File)) {
      throw new Error("网页端请直接传 File 对象（localStorage 无文件系统路径）");
    }
    const p = await communityPrepareUpload(file);
    const preparedId = communityStageUpload(p);
    return {
      handled: true,
      value: {
        preparedId,
        originalBytes: file.size,
        finalBytes: p.full.length,
        w: p.w,
        h: p.h,
        fmt: p.fmt,
        preview: p.preview,
      },
    };
  }
  if (cmd === "community_upload_image") {
    const { communityTakeUpload, communitySendUpload } = await import("./communityImage");
    const p = communityTakeUpload(String(args?.preparedId ?? ""));
    if (!p) throw new Error("暂存已失效，请重新选图");
    return { handled: true, value: await communitySendUpload(args?.scope === "feedback" ? "feedback" : "post", p) };
  }
  if (cmd === "community_v2_set_avatar") {
    const { communityTakeUpload, communitySendUpload } = await import("./communityImage");
    const p = communityTakeUpload(String(args?.preparedId ?? ""));
    if (!p) throw new Error("暂存已失效，请重新选图");
    return { handled: true, value: await communitySendUpload("avatar", p) };
  }
  if (cmd === "community_discard_prepared") {
    const { communityDiscardUpload } = await import("./communityImage");
    communityDiscardUpload(String(args?.preparedId ?? ""));
    return { handled: true, value: undefined };
  }
  if (cmd === "community_feedback_image_data") {
    const r = await fetch(
      "/app/anibox/api/bridge/webapp/community/image-data?id=" + encodeURIComponent(String(args?.id ?? args ?? "")),
      { credentials: "include" },
    );
    const j = await r.json().catch(() => null);
    if (j && j.ok === false && j.error) throw new Error(String(j.error));
    return { handled: true, value: j };
  }

  // 在线字幕下载：网页端补齐 localStorage 备忘与 { mounted: false, title, data } 返回形状
  if (cmd === "subtitle_download") {
    const payload = (args ?? {}) as Record<string, unknown>;
    const r = await apiPost("/app/anibox/api/bridge/webapp/desktop/invoke", { cmd, args: payload });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    const resp = r as { mounted?: boolean; title?: string; data?: string };
    if (resp?.data) {
      try {
        localStorage.setItem(`fntv:subtitle:${resp.title ?? "sub"}`, resp.data);
      } catch {
        /* 容量超限：仍返回原始响应 */
      }
      return { handled: true, value: { mounted: false, title: resp.title, data: resp.data } };
    }
    return { handled: true, value: r };
  }

  // 桌面命令族
  if (
    cmd.startsWith("trakt_") ||
    cmd.startsWith("bgm_") ||
    cmd.startsWith("webrs_") ||
    cmd.startsWith("sorani_") ||
    DESKTOP_CMDS.has(cmd)
  ) {
    if (cmd === "webrs_play") {
      const epUrl = String(args?.episodeUrl ?? args?.url ?? "");
      const streamUrl = String(args?.proxyUrl ?? args?.url ?? "");
      const title = String(args?.title ?? "在线播放");
      const epName = String(args?.episode ?? "正片");
      const ruleName = String(args?.ruleName ?? "在线源");
      const kind = streamUrl.toLowerCase().includes("m3u8") ? "hls" : "direct";
      emitLocal("webapp-play-webrs", {
        seriesId: `webrs:${ruleName}:${title}`,
        seriesTitle: title,
        episodes: [
          {
            guid: `webrs:${epUrl || streamUrl}`,
            vid: epUrl || streamUrl,
            title: epName,
            episodeNumber: 1,
            streamUrl,
            streamKind: kind,
            webrsRuleName: ruleName,
            webrsEpisodeUrl: epUrl,
          },
        ],
        initialIndex: 0,
        sourceKind: "webrs",
        ruleName,
        poster: typeof args?.poster === "string" ? args.poster : undefined,
        returnView: "detail",
      });
      return { handled: true, value: undefined };
    }
    let payload = (args ?? {}) as Record<string, unknown>;
    if (DESKTOP_ARG_WRAP.has(cmd) && payload.arg && typeof payload.arg === "object") {
      payload = payload.arg as Record<string, unknown>;
    }
    const r = await apiPost("/app/anibox/api/bridge/webapp/desktop/invoke", { cmd, args: payload });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    return { handled: true, value: r };
  }

  if (cmd === "iptv_play") {
    const r = await apiPost("/app/anibox/api/bridge/webapp/desktop/invoke", {
      cmd: "iptv_play_probe",
      args: args ?? {},
    });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    const picked = String((r as any)?.picked ?? args?.url ?? "");
    if (!picked) throw new Error("频道地址为空");
    emitLocal("webapp-play-live", { title: String(args?.title ?? "直播"), url: picked });
    return { handled: true, value: undefined };
  }

  if (cmd.startsWith("community_v2_") || cmd.startsWith("community_admin_") || COMMUNITY_V1_CMDS.has(cmd)) {
    const r = await apiPost("/app/anibox/api/bridge/webapp/community/invoke", { cmd, args: args ?? {} });
    if (r && r.ok === false && r.error) throw new Error(String(r.error));
    return { handled: true, value: r };
  }

  // 观影历史 / 年度报告 / 播放会话回填
  if (cmd === "get_watch_history") {
    const { fetchWatchHistory } = await import("./watchHistory");
    return { handled: true, value: await fetchWatchHistory() };
  }
  if (cmd === "get_watch_report") {
    const { fetchWatchReport } = await import("./watchHistory");
    return { handled: true, value: await fetchWatchReport() };
  }
  if (cmd === "record_watch_session") {
    const { recordWatchSessionRemote } = await import("./watchHistory");
    await recordWatchSessionRemote({
      guid: String(args?.guid ?? ""),
      watchedMs: Number(args?.watchedMs ?? 0),
      durationMs: Number(args?.durationMs ?? 0),
      progress: typeof args?.progress === "number" ? args.progress : undefined,
      finished: typeof args?.finished === "boolean" ? args.finished : undefined,
      meta: args?.meta && typeof args.meta === "object" ? args.meta : undefined,
    });
    return { handled: true, value: undefined };
  }
  if (cmd === "watched_get_all") {
    return { handled: true, value: { items: [] as string[] } };
  }

  if (cmd === "tmdb_show_details") {
    const arg = args?.arg && typeof args.arg === "object" ? args.arg : (args ?? {});
    const r = (await apiPost("/app/anibox/api/bridge/tmdb/show", {
      tmdbId: arg.tmdbId,
      trimId: arg.trimId,
      imdbId: arg.imdbId,
      title: arg.title,
      year: arg.year,
      mediaType: arg.mediaType,
      seasonNumber: arg.seasonNumber,
      force: !!arg.force,
    })) as any;
    if (r && typeof r === "object" && "ok" in r) {
      if (r.ok === false) return { handled: true, value: { error: String(r.error ?? "TMDB 请求失败") } };
      return { handled: true, value: r.data ?? null };
    }
    return { handled: true, value: r };
  }

  // 播放命令改派本地事件导航到 PlayerPage
  if (cmd === "play_item" || cmd === "external-play") {
    emitLocal("webapp-play", {
      guid: String(args?.guid ?? ""),
      mediaGuid: String(args?.mediaGuid ?? ""),
    });
    return { handled: true, value: undefined };
  }

  // 杂项与会话
  if (cmd === "get-version") return { handled: true, value: { version: "webapp" } };
  if (cmd === "version-info") {
    apiGet("/app/anibox/api/status")
      .then((st: any) => {
        const v = st?.version ?? "";
        const disp = /^\d+\.\d+(\.\d+)*$/.test(v) ? v + "-web" : v;
        emitLocal("version-info", { version: disp });
      })
      .catch(() => {});
    return { handled: true, value: undefined };
  }
  if (cmd === "settings:list-changelogs") return { handled: true, value: [] };
  if (cmd === "settings:read-changelog") return { handled: true, value: { content: "" } };
  if (cmd === "settings:check-update") {
    return { handled: true, value: { ok: false, message: "网页端更新走飞牛应用中心" } };
  }
  if (cmd === "library-index:read") {
    try {
      const v = localStorage.getItem("fntv:webapp-library-index");
      return { handled: true, value: v ? { ok: true, items: JSON.parse(v) } : { ok: false } };
    } catch {
      return { handled: true, value: { ok: false } };
    }
  }
  if (cmd === "library-index:write") {
    try {
      localStorage.setItem("fntv:webapp-library-index", JSON.stringify((Array.isArray(args) ? args[0] : args) ?? []));
      return { handled: true, value: { ok: true } };
    } catch {
      return { handled: true, value: { ok: false } };
    }
  }
  if (cmd === "log-message" || cmd === "dev_log") return { handled: true, value: undefined };
  if (cmd === "settings:open-external" || cmd === "app:open-external") {
    try {
      window.open(String(Array.isArray(args) ? args[0] : args ?? ""), "_blank", "noopener");
    } catch {
      /* ignore */
    }
    return { handled: true, value: undefined };
  }
  if (cmd === "app:qr-image") {
    const value = await fetch("/app/anibox/qrcode.png")
      .then((r) => (r.ok ? r.blob() : Promise.reject(new Error("http " + r.status))))
      .then(
        (blob) =>
          new Promise<any>((resolve) => {
            const fr = new FileReader();
            fr.onload = () => resolve({ ok: true, dataUri: fr.result });
            fr.onerror = () => resolve({ ok: false });
            fr.readAsDataURL(blob);
          }),
      )
      .catch(() => ({ ok: false }));
    return { handled: true, value };
  }

  if (NOT_SUPPORTED.has(cmd)) {
    return { handled: true, value: undefined };
  }

  return { handled: false };
}
