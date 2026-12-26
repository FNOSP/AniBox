// desktop_invoke.go —— [lc-2540] 桌面命令族统一入口（trakt/bgm/iptv/杂项 → 各 desktop_*.go）。
//
// 与 webappInvoke 同构：POST /app/anibox/api/bridge/webapp/desktop/invoke {cmd, args}
// 带浏览器 Cookie 的 fnOS 会话（供 trakt_sync_history 扫库等需要飞牛身份的命令）。
package bridge

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// fnOSPostFunc 浏览器会话的 fnOS POST 调用（桌面命令族里需要飞牛身份的用）。
type fnOSPostFunc func(path string, body any) (map[string]any, error)

type desktopInvokeBody struct {
	Cmd    string          `json:"cmd"`
	Args   json.RawMessage `json:"args"`
	Cookie string          `json:"cookie"`
}

func (b *Bridge) MountDesktop(mux *http.ServeMux) {
	mux.HandleFunc("/app/anibox/api/bridge/webapp/desktop/invoke", b.desktopInvoke)
}

func (b *Bridge) desktopInvoke(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	var body desktopInvokeBody
	if err := json.NewDecoder(io.LimitReader(r.Body, 8*1024*1024)).Decode(&body); err != nil {
		writeErr(w, http.StatusBadRequest, "bad json: "+err.Error())
		return
	}
	var args map[string]any
	if len(body.Args) > 0 && string(body.Args) != "null" {
		if err := json.Unmarshal(body.Args, &args); err != nil {
			writeErr(w, http.StatusBadRequest, "bad args: "+err.Error())
			return
		}
	}
	if args == nil {
		args = map[string]any{}
	}
	call, hasStoredToken := b.authedFnOSCall(r)
	fnPost := func(path string, payload any) (map[string]any, error) {
		if !hasStoredToken {
			return nil, errors.New("尚未登录飞牛影视，请先登录")
		}
		raw, _ := json.Marshal(payload)
		return b.callFnOSJSON(http.MethodPost, path, json.RawMessage(raw), call)
	}

	data, err := b.desktopDispatch(r, body.Cmd, args, fnPost)
	if err != nil {
		writeJSON(w, http.StatusOK, map[string]any{"ok": false, "error": err.Error()})
		return
	}
	writeJSON(w, http.StatusOK, data)
}

func (b *Bridge) desktopDispatch(r *http.Request, cmd string, a map[string]any, fnPost fnOSPostFunc) (any, error) {
	switch cmd {
	/* ── trakt（desktop_trakt.go）── */
	case "trakt_status":
		return b.traktCmdStatus(r)
	case "trakt_set_credentials":
		return b.traktCmdSetCredentials(r, a)
	case "trakt_clear_credentials":
		return b.traktCmdClearCredentials(r)
	case "trakt_device_start":
		return b.traktCmdDeviceStart()
	case "trakt_device_poll":
		return b.traktCmdDevicePoll(r, a)
	case "trakt_disconnect":
		return b.traktCmdDisconnect(r)
	case "trakt_discover":
		return b.traktCmdDiscover(a)
	case "trakt_calendar_week":
		return b.traktCmdCalendarWeek(a, fnPost, r)
	case "trakt_toggle_watch":
		return b.traktCmdToggleWatch(r, a)
	case "trakt_dismiss_continue":
		return b.traktCmdDismissContinue(r, a)
	case "trakt_watch_history":
		return b.traktCmdWatchHistory(r, a)
	case "trakt_user_stats":
		return b.traktCmdUserStats(r, a)
	case "trakt_scrobble":
		return b.traktCmdScrobble(r, a)
	case "trakt_sync_history":
		return b.traktCmdSyncHistory(r, fnPost)
	case "trakt_tracking_overview":
		return b.traktCmdTrackingOverview(a, fnPost, r)

	/* ── bgm（desktop_bgm.go）── */
	case "bgm_calendar":
		return b.bgmCmdCalendar(a)
	case "bgm_subject":
		return b.bgmCmdSubject(a)
	case "bgm_episodes":
		return b.bgmCmdEpisodes(a)
	case "bgm_characters":
		return b.bgmCmdPassthrough(a, "/v0/subjects/%s/characters", "id", "chars", 7*24*time.Hour)
	case "bgm_related":
		return b.bgmCmdPassthrough(a, "/v0/subjects/%s/subjects", "id", "related", 7*24*time.Hour)
	case "bgm_persons":
		return b.bgmCmdPassthrough(a, "/v0/subjects/%s/persons", "id", "persons", 7*24*time.Hour)
	case "bgm_reviews":
		return b.bgmCmdP1List(a, "reviews")
	case "bgm_comments":
		return b.bgmCmdP1List(a, "comments")
	case "bgm_season":
		return b.bgmCmdSeason(a)
	case "bgm_match":
		return b.bgmCmdMatch(a)
	/* [lc-2568] 手动纠正匹配（详情页 Bangumi 区「纠正匹配」弹窗，桌面 bgm.rs e9553efe） */
	case "bgm_search":
		return b.bgmCmdSearch(a)
	case "bgm_match_override":
		return b.bgmCmdMatchOverride(a)
	case "bgm_match_clear":
		return b.bgmCmdMatchClear(a)
	case "bgm_account_status":
		return b.bgmCmdAccountStatus(r)
	case "bgm_account_bind":
		return b.bgmCmdAccountBind(r, a)
	case "bgm_account_unbind":
		return b.bgmCmdAccountUnbind(r)
	case "bgm_account_set_remember":
		return b.bgmCmdSetRemember(r, a)
	case "bgm_collect_get":
		return b.bgmCmdCollectGet(r, a)
	case "bgm_collect_set":
		return b.bgmCmdCollectSet(r, a)
	case "bgm_collect_stats":
		return b.bgmCmdCollectStats(r)
	case "bgm_episode_watched":
		return b.bgmCmdEpisodeWatched(r, a)
	case "bgm_watching_covers":
		return b.bgmCmdWatchingCovers(r, a)
	case "bgm_person":
		return b.handleBgmPerson(a)
	case "bgm_person_works":
		return b.handleBgmPersonWorks(a)

	/* ── iptv（desktop_iptv.go）── */
	case "iptv_channels_get":
		return b.iptvCmdChannelsGet()
	case "iptv_sources_test":
		return b.handleIptvSourcesTest(a)
	case "iptv_play_probe":
		// 桌面 iptv_play = 探速择优后拉起播放器；网页端只做择优（platform 层改派本地事件）
		urls := []string{}
		if v, ok := a["urls"].([]any); ok {
			for _, u := range v {
				if s := strOf(u); s != "" {
					urls = append(urls, s)
				}
			}
		}
		if first := strOf(a["url"]); first != "" && (len(urls) == 0 || urls[0] != first) {
			urls = append([]string{first}, urls...)
		}
		return map[string]any{"picked": iptvPlayProbe(urls)}, nil

	/* ── [lc-2548] TMDB 详情族（演员表/季剧照/评分分布/演员详情与入库匹配）── */
	case "tmdb_credits":
		return b.handleTmdbCredits(a)
	case "tmdb_person":
		return b.handleTmdbPerson(a)
	case "match_library_works":
		return b.handleMatchLibraryWorks(a, fnPost)
	case "tmdb_season_stills":
		return b.handleTmdbSeasonStills(a)
	case "tmdb_rating_details":
		return b.handleTmdbRatingDetails(a)

	/* ── [lc-2568] 详情页弹幕三源摘要（影院版式技术规格区的弹幕卡片）── */
	case "danmaku_detail_summary":
		return b.handleDanmakuDetailSummary(a)

	/* ── [lc-2681] 详情页与首页轮播艺术图偏好持久化（desktop_artwork.go）── */
	case "read_detail_artwork":
		return b.handleReadDetailArtwork(a)
	case "read_detail_artwork_batch":
		return b.handleReadDetailArtworkBatch(a)
	case "set_detail_artwork":
		return b.handleSetDetailArtwork(a)

	/* ── [lc-2548] 元数据编辑（搜索 + 本地 override）── */
	case "metadata_search":
		return b.handleMetadataSearch(a)
	case "metadata_get_override":
		return b.handleMetadataGetOverride(a)
	case "metadata_set_override":
		return b.handleMetadataSetOverride(a)
	case "metadata_clear_override":
		return b.handleMetadataClearOverride(a)

	/* ── [lc-2548/2551] 字幕搜索/下载（六源：四 API 源 + subhd/acgrip 论坛源）── */
	case "subtitle_search":
		return b.handleSubtitleSearchV2(a)
	case "subtitle_download":
		return b.handleSubtitleDownloadV2(a)
	case "subtitle_source_login":
		return b.handleSubtitleSourceLogin(a)

	/* ── 反馈工单与诊断（官网后台 v1 stats.690075.xyz + 社区 v2 inbox.690075.xyz）── */
	case "feedback_submit":
		return b.handleFeedbackSubmit(r, a)
	case "feedback_list":
		return b.handleFeedbackList(r)
	case "feedback_thread":
		return b.handleFeedbackThread(a)
	case "feedback_reply":
		return b.handleFeedbackReply(a)
	case "feedback_submit_v2":
		return b.handleFeedbackSubmitV2(r, a)
	case "feedback_mine_v2":
		return b.handleFeedbackMineV2(r)
	case "feedback_thread_v2":
		return b.handleFeedbackThreadV2(r, a)
	case "feedback_reply_v2":
		return b.handleFeedbackReplyV2(r, a)
	case "feedback_log_info":
		return b.handleFeedbackLogInfo(r)
	case "feedback_read_log":
		return b.handleFeedbackReadLog(r, a)
	case "feedback_diagnostics":
		return b.handleFeedbackDiagnostics(r)
	case "usage_stats_get":
		return b.handleUsageStatsGet()
	case "usage_stats_set":
		return b.handleUsageStatsSet(r, a)

	/* ── 在线源引擎（webrs_* / tvbox_import / sorani_*，对齐桌面端）── */
	case "webrs_rules":
		return b.webrsCmdRules()
	case "webrs_search":
		return b.webrsCmdSearch(a)
	case "webrs_search_multi":
		return b.webrsCmdSearchMulti(a)
	case "webrs_add_rule":
		return b.webrsCmdAddRule(a)
	case "webrs_remove_rule":
		return b.webrsCmdRemoveRule(a)
	case "webrs_chapters":
		return b.webrsCmdChapters(a)
	case "webrs_resolve":
		return b.webrsCmdResolve(a)
	case "webrs_catalog":
		return b.webrsCmdCatalog(a)
	case "webrs_install_rule":
		return b.webrsCmdInstallRule(a)
	case "webrs_update_rule":
		return b.webrsCmdUpdateRule(a)
	case "webrs_check_updates":
		return b.webrsCmdCheckUpdates()
	case "webrs_maccms_catalog":
		return b.webrsCmdMaccmsCatalog(a)
	case "webrs_maccms_install":
		return b.webrsCmdMaccmsInstall(a)
	case "tvbox_import":
		return b.webrsCmdTvboxImport(a)
	case "sorani_account_status":
		return b.soraniCmdAccountStatus()
	case "sorani_login_config":
		return b.soraniCmdLoginConfig()
	case "sorani_register_config":
		return b.soraniCmdRegisterConfig()
	case "sorani_captcha":
		return b.soraniCmdCaptcha(a)
	case "sorani_send_code":
		return b.soraniCmdSendCode(a)
	case "sorani_register":
		return b.soraniCmdRegister(a)
	case "sorani_login":
		return b.soraniCmdLogin(a)
	case "sorani_logout":
		return b.soraniCmdLogout()

	/* ── trakt_scrobble_guid（播放页打点：play/info 解析 → scrobble；桌面 trakt_sync.rs:1564）── */
	case "trakt_scrobble_guid":
		{
			guid := strings.TrimSpace(strOf(a["itemGuid"]))
			action := strings.TrimSpace(strOf(a["action"]))
			progress := jsNum(a["progress"])
			if !b.traktConnectedFor(r) || guid == "" || strings.HasPrefix(guid, "webrs:") ||
				(action != "start" && action != "pause" && action != "stop") {
				return map[string]any{"skipped": true}, nil
			}
			if action != "stop" && (progress < 1.0 || progress >= 92) {
				return map[string]any{"skipped": true, "reason": "threshold"}, nil
			}
			info, err := fnPost("/v/api/v1/play/info", map[string]any{"item_guid": guid})
			if err != nil {
				return map[string]any{"skipped": true, "reason": "no_tmdb_id"}, nil
			}
			item, _ := info["data"].(map[string]any)["item"].(map[string]any)
			if item == nil {
				return map[string]any{"skipped": true, "reason": "no_tmdb_id"}, nil
			}
			tid := parseTrimID(strOf(item["trim_id"]))
			if tid <= 0 {
				return map[string]any{"skipped": true, "reason": "no_tmdb_id"}, nil
			}
			mt := "tv"
			if strings.EqualFold(strOf(item["type"]), "movie") {
				mt = "movie"
			}
			res, err := b.traktCmdScrobble(r, map[string]any{
				"action": action, "mediaType": mt, "tmdbId": tid, "progress": progress,
				"season": item["season_number"], "episode": item["episode_number"],
			})
			if err != nil {
				if action == "stop" && progress >= 92 {
					// 降级 sync/history（桌面同款兜底）
					kind := mt + "s"
					body := map[string]any{kind: []any{map[string]any{"ids": map[string]any{"tmdb": tid}}}}
					if mt == "tv" {
						body[kind] = []any{map[string]any{
							"ids": map[string]any{"tmdb": tid},
							"seasons": []any{map[string]any{
								"number": item["season_number"], "episodes": []any{map[string]any{"number": item["episode_number"]}},
							}},
						}}
					}
					if _, _, err2 := b.traktReqRaw(http.MethodPost, "/sync/history", mustJSONCommunity(body)); err2 == nil {
						return map[string]any{"ok": true, "fallback": "sync_history"}, nil
					}
					return map[string]any{"ok": false}, nil
				}
				return map[string]any{"ok": false}, nil
			}
			return map[string]any{"ok": true, "action": action, "data": res}, nil
		}
	}

	return nil, fmt.Errorf("[desktop] 未实现的命令: %s", cmd)
}
