// components/settings/AboutProjectCard.tsx —— 「缓存与关于」中的项目说明、当前版本介绍、更新检查反馈与官方链接模块。
import { useState } from "react";
import {
  ChevronDown as IcoChevronDown,
  ChevronUp as IcoChevronUp,
  Download as IcoDownload,
  ExternalLink as IcoExternal,
  FileText as IcoFile,
  Globe as IcoGlobe,
  RefreshCw as IcoRefresh,
  ShieldCheck as IcoLicense,
  Star as IcoStar,
  Tag as IcoTag,
} from "@/components/icons";
import type { WebUpdateResult } from "../../lib/webUpdate";
import { SettingsGroup, SettingsRow } from "./SettingsControls";

export const ANIBOX_OFFICIAL_URL = "https://690075.xyz";
export const ANIBOX_GITHUB_URL = "https://github.com/FNOSP/AniBox";
export const ANIBOX_RELEASES_URL = `${ANIBOX_GITHUB_URL}/releases`;
export const ANIBOX_LICENSE_URL = "https://www.gnu.org/licenses/agpl-3.0.html";
export const ANIBOX_NOTICES_URL = `${ANIBOX_GITHUB_URL}/blob/main/THIRD_PARTY_NOTICES.md`;

const PROJECT_SUMMARY =
  "AniBox 是面向飞牛影视（fnOS）的跨端开源客户端与 NAS 增强应用，独立端口直连、零改动原媒体库且支持多人账号隔离。Web 端提供放映厅轮播、影院详情、mpv 风格网页播放器、手机竖屏与横屏真全屏适配及本地片头片尾音频指纹分析，并提供弹幕源、IPTV 直播源、红果短剧、详情页在线源与音乐源等可选第三方扩展模块（默认全部关闭，须由用户逐项阅读免责条款并手动确认后按需开启），可通过授权码供桌面端与 Android 端（手机 / 平板 / 车机）共享使用。";

export interface UpdateCheckFeedback {
  checkedAt: number;
  result?: WebUpdateResult;
  error?: string;
}

function formatCheckedTime(ts: number): string {
  if (!ts) return "";
  const diffSec = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (diffSec < 60) return "刚刚检查";
  if (diffSec < 3600) return `${Math.floor(diffSec / 60)} 分钟前检查`;
  const d = new Date(ts);
  const hh = String(d.getHours()).padStart(2, "0");
  const mm = String(d.getMinutes()).padStart(2, "0");
  return `${hh}:${mm} 检查`;
}

export function AboutProjectCard({
  version,
  versionNotes,
  checkingUpdate,
  updateFeedback,
  onCheckUpdate,
  onOpenUpdateModal,
  onOpenDisclaimer,
}: {
  version?: string;
  versionNotes?: string;
  checkingUpdate: boolean;
  updateFeedback: UpdateCheckFeedback | null;
  onCheckUpdate: () => void;
  onOpenUpdateModal: (res: WebUpdateResult) => void;
  onOpenDisclaimer: () => void;
}) {
  const [notesExpanded, setNotesExpanded] = useState(false);

  const cleanVersion = (version || "").replace(/^v/i, "").trim();
  const notesText = (versionNotes || "").trim();
  const canToggleNotes = notesText.length > 130;

  const updRes = updateFeedback?.result;
  const updErr = updateFeedback?.error;
  const checkedLabel = updateFeedback ? formatCheckedTime(updateFeedback.checkedAt) : "";

  return (
    <>
      <SettingsGroup title="关于 AniBox">
        <div className="spg-about-hero">
          <img
            className="spg-about-logo"
            src={`${import.meta.env.BASE_URL}anibox-logo-128.png`}
            alt="AniBox"
            width={44}
            height={44}
          />
          <div className="spg-about-head">
            <div className="spg-about-title-row">
              <span className="spg-about-name">AniBox</span>
              {cleanVersion && <span className="spg-about-ver-pill">v{cleanVersion}</span>}
              <span className="spg-about-ver-pill is-subtle">飞牛 NAS Web 端</span>
            </div>
            <p className="spg-about-desc">{PROJECT_SUMMARY}</p>
          </div>
        </div>

        <SettingsRow
          label="当前版本"
          value={cleanVersion ? `v${cleanVersion}` : "读取中"}
          control={
            <div className="spg-inline-group">
              {updRes?.hasUpdate && updRes.downloadUrl && (
                <button
                  type="button"
                  className="spg-btn is-primary"
                  onClick={() => onOpenUpdateModal(updRes)}
                >
                  <IcoDownload size={13} />
                  <span>更新至 v{updRes.latestVersion}</span>
                </button>
              )}
              <button
                type="button"
                className="spg-btn"
                disabled={checkingUpdate}
                onClick={onCheckUpdate}
              >
                <IcoRefresh size={13} />
                <span>{checkingUpdate ? "检查中…" : "检查更新"}</span>
              </button>
            </div>
          }
        />

        {updateFeedback && (
          <div className="spg-row is-block">
            <div className="spg-about-upd-bar">
              {updErr ? (
                <div className="spg-about-upd-state is-err">
                  <i className="spg-dot err" aria-hidden="true" />
                  <span>{updErr}</span>
                </div>
              ) : updRes?.hasUpdate ? (
                <div className="spg-about-upd-state is-accent">
                  <i className="spg-dot ok" aria-hidden="true" />
                  <span>发现新版本 v{updRes.latestVersion}</span>
                  {updRes.sourceLabel && (
                    <span className="spg-about-meta-tag">{updRes.sourceLabel}</span>
                  )}
                  {updRes.publishedAt && (
                    <span className="spg-about-meta-dim">{updRes.publishedAt}</span>
                  )}
                </div>
              ) : (
                <div className="spg-about-upd-state">
                  <i className="spg-dot ok" aria-hidden="true" />
                  <span>当前已是最新版本</span>
                  {updRes?.latestVersion && (
                    <span className="spg-about-meta-tag">线上正式版 v{updRes.latestVersion}</span>
                  )}
                  {updRes?.sourceLabel && (
                    <span className="spg-about-meta-tag">{updRes.sourceLabel}</span>
                  )}
                </div>
              )}
              {checkedLabel && <span className="spg-about-meta-dim">{checkedLabel}</span>}
            </div>
          </div>
        )}

        {notesText && (
          <div className="spg-row is-block">
            <div className="spg-block-head">
              <span className="spg-row-label">
                当前版本说明{cleanVersion ? ` (v${cleanVersion})` : ""}
              </span>
              {canToggleNotes && (
                <button
                  type="button"
                  className="spg-link-btn"
                  onClick={() => setNotesExpanded((v) => !v)}
                >
                  {notesExpanded ? <IcoChevronUp size={13} /> : <IcoChevronDown size={13} />}
                  <span>{notesExpanded ? "收起" : "展开全部"}</span>
                </button>
              )}
            </div>
            <p className={`spg-about-notes${notesExpanded ? " is-expanded" : ""}`}>{notesText}</p>
          </div>
        )}
      </SettingsGroup>

      <SettingsGroup title="项目与链接">
        <SettingsRow
          label="官方网站"
          value="690075.xyz"
          control={
            <a
              className="spg-btn"
              href={ANIBOX_OFFICIAL_URL}
              target="_blank"
              rel="noopener noreferrer"
            >
              <IcoGlobe size={13} />
              <span>访问官网</span>
              <IcoExternal size={12} />
            </a>
          }
        />
        <SettingsRow
          label="GitHub 仓库"
          value="FNOSP/AniBox"
          stack
          control={
            <div className="spg-inline-group">
              <a
                className="spg-btn"
                href={ANIBOX_GITHUB_URL}
                target="_blank"
                rel="noopener noreferrer"
              >
                <IcoStar size={13} />
                <span>点个星标</span>
              </a>
              <a
                className="spg-btn"
                href={ANIBOX_RELEASES_URL}
                target="_blank"
                rel="noopener noreferrer"
              >
                <IcoTag size={13} />
                <span>版本发布</span>
              </a>
              <a
                className="spg-btn"
                href={ANIBOX_GITHUB_URL}
                target="_blank"
                rel="noopener noreferrer"
              >
                <span>打开仓库</span>
                <IcoExternal size={12} />
              </a>
            </div>
          }
        />
        <SettingsRow
          label="开源许可"
          value="GNU AGPL-3.0"
          control={
            <div className="spg-inline-group">
              <a
                className="spg-btn"
                href={ANIBOX_NOTICES_URL}
                target="_blank"
                rel="noopener noreferrer"
              >
                <span>第三方声明</span>
                <IcoExternal size={12} />
              </a>
              <a
                className="spg-btn"
                href={ANIBOX_LICENSE_URL}
                target="_blank"
                rel="noopener noreferrer"
              >
                <IcoLicense size={13} />
                <span>许可证全文</span>
              </a>
            </div>
          }
        />
        <SettingsRow
          label="免责声明"
          control={
            <button type="button" className="spg-btn" onClick={onOpenDisclaimer}>
              <IcoFile size={13} />
              <span>查看声明</span>
            </button>
          }
        />
        <div className="spg-row is-block">
          <div className="spg-about-attrib">
            <span>This product uses the TMDB API but is not endorsed or certified by TMDB.</span>
            <span className="spg-about-attrib-links">
              <a href="https://www.themoviedb.org/" target="_blank" rel="noopener noreferrer">
                themoviedb.org
              </a>
              <a href="https://bgm.tv/" target="_blank" rel="noopener noreferrer">
                Bangumi 番组计划
              </a>
            </span>
          </div>
        </div>
      </SettingsGroup>
    </>
  );
}
