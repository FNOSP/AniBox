/* [lc-1535] 从 App.tsx 拆出（纯搬移，逻辑与注释未改动）。 */
import { useEffect, useState, type Ref } from "react";
import { getVersion } from "@/platform/api-app";
import { IcoFolder, IcoGrid, IcoHome, IcoLive, IcoMovie, IcoStar, IcoTv } from "../../icons";
import { ChevronDown as IcoChevronDownL, ChevronUp as IcoChevronUpL, Clapperboard as IcoJavHubL, Clock as IcoClockL, Cloud as IcoCloudL, Image as IcoImageL, MessageSquare as IcoMsgL, Settings as IcoGearL, Sparkles as IcoSparklesL } from "@/components/icons";
import { SIDEBAR_BRAND_TITLE, SIDEBAR_SPONSOR_HINT } from "../sponsor/sponsorConfig";


export const SIDEBAR_CATS = [
  // [lc-1805f] 分类 types 对齐飞鲸 MediaType.fromCategory：全部 = commonlyUsed 四类
  // （空数组会以 tags.type:[] 发给服务端，行为未定义）；直播 = "LiveChannel"
  // （"Live" 不是合法类型值，服务端当未知类型过滤，直播分类页结果不对）。
  { key: "全部", types: ["Movie", "TV", "Directory", "Video"] as string[], ico: <IcoGrid />, sumKey: "total" },
  { key: "电影", types: ["Movie"], ico: <IcoMovie />, sumKey: "movie" },
  { key: "电视节目", types: ["TV"], ico: <IcoTv />, sumKey: "tv" },
  { key: "电视直播", types: ["LiveChannel"], ico: <IcoLive />, sumKey: "live" },
  // [lc-1650] 「其他」必须带上 Directory：飞牛 mediadb/sum 的 video 计数把**未识别文件夹**
  // 也算进去了（实测 sum.video=2，而 tags.type=["Video"] 查出来 0 条、那 2 条其实是 Directory）。
  // 只查 Video 会出现「侧栏显示 2、点进去空的」。
  { key: "其他", types: ["Video", "Directory"], ico: <IcoFolder />, sumKey: "video" },
];


export function Sidebar({
  activeGuid,
  collapsed,
  sum,
  favTotal,
  onOpenFav,
  onOpenCat,
  onOpenJavHub,
  onOpenCloud115,
  onOpenGallery,
  onHome,
  onOpenSettings,
  onOpenSponsor,
  onOpenFeedback,
  onOpenHistory,
  onOpenSmartSkip,
  feedbackUnread = 0,
  rootRef,
}: {
  activeGuid: string | null;
  collapsed?: boolean;
  /** [lc-1708] 侧栏根节点引用：供 App 做「点击侧栏外部自动收起」的命中判断。 */
  rootRef?: Ref<HTMLElement>;
  username?: string;
  server?: string;
  sum: Record<string, number>;
  favTotal: number | null;
  onOpenFav: () => void;
  onOpenCat: (cat: { key: string; types: string[] }) => void;
  /** [lc-1907] 打开 JavHub 页（番号刮削媒体库） */
  onOpenJavHub: () => void;
  /** [lc-2354/2357/2363] 打开 Pixiv 图库页（Pixiv 排行/搜索 + 本地图片） */
  onOpenGallery: () => void;
  /** [lc-1779] 打开 115 网盘页（扫码登录 + 文件浏览 + 直链/转码播放） */
  onOpenCloud115: () => void;
  onHome: () => void;
  /** [lc-128] 打开设置面板（缓存上限 / 占用 / 清理 + 关于） */
  onOpenSettings: () => void;
  /** 点击底部卡片 → 弹出赞助支持界面（爱发电 + 微信赞赏码） */
  onOpenSponsor?: () => void;
  /** 保留向后兼容签名 */
  onOpenAccount?: () => void;
  /** [lc-1599] 打开反馈面板（工单制：提交 / 我的工单 / 会话） */
  onOpenFeedback: () => void;
  /** [lc-1615] 打开观影记录页（原「阶段3接入」toast 占位改真页面） */
  onOpenHistory: () => void;
  /** 打开 NAS 本地片头片尾分析独立管理页 */
  onOpenSmartSkip?: () => void;
  /** [lc-1701] 未读工单数（>0 时「反馈」入口显示红色数字角标） */
  feedbackUnread?: number;
}) {
  // 快捷操作卡折叠态：持久化键与主仓库 embyWall.ts 相同（'1'=收起成图标行，缺省=展开）
  const [cardFold, setCardFold] = useState(
    () => localStorage.getItem("fntvSidebarActions.collapsed") === "1",
  );
  const [appVer, setAppVer] = useState("4.0.0");
  useEffect(() => {
    getVersion().then(setAppVer).catch(() => {});
  }, []);
  function setFold(v: boolean) {
    if (v === cardFold) return;
    setCardFold(v);
    try {
      localStorage.setItem("fntvSidebarActions.collapsed", v ? "1" : "0");
    } catch {
      /* ignore */
    }
  }
  return (
    <aside ref={rootRef} className={`sidebar ${collapsed ? "collapsed" : ""}`}>
      <div className={`side-item ${activeGuid === null ? "active" : ""}`} onClick={onHome}>
        <span className="side-ico">
          <IcoHome />
        </span>{" "}
        首页
      </div>
      <div className={`side-item ${activeGuid === "_fav" ? "active" : ""}`} onClick={onOpenFav}>
        <span className="side-ico">
          <IcoStar />
        </span>{" "}
        收藏
        <span className="side-count">{favTotal ?? ""}</span>
      </div>
      {onOpenSmartSkip && (
        <div className={`side-item ${activeGuid === "_smart_skip" ? "active" : ""}`} onClick={onOpenSmartSkip}>
          <span className="side-ico">
            <IcoSparklesL size={15} strokeWidth={1.8} />
          </span>{" "}
          片头片尾
        </div>
      )}
      {/* [lc-2364] Pixiv 图库入口**已隐藏**（用户要求搁置）。
          搁置原因（实测，不是猜测）：本机到 www.pixiv.net 的 TCP 443 在 TLS 握手
          阶段被 RST、QUIC 也 ERR_QUIC_PROTOCOL_ERROR（Chrome 验证），
          原项目 Pixiv-Shaft 靠 Cronet(QUIC) 绕过，这条路在 Rust 侧无法复用。
          **代码全部保留**（pixiv.rs / GalleryPage / 自建镜像 pixiv.690075.xyz），
          要恢复只需把下面这段的 `false &&` 去掉。
          图片走自建镜像本是通的（200/761KB 真 JPEG），卡的是 API。 */}
      {false && (
        <div className={`side-item ${activeGuid === "_gallery" ? "active" : ""}`} onClick={onOpenGallery}>
          <span className="side-ico">
            <IcoImageL size={15} strokeWidth={1.8} />
          </span>{" "}
          Pixiv
        </div>
      )}
      {/* [lc-1907] JavHub：番号识别 + 番号刮削的条目页（扫描分流结果都在这） */}
      <div className={`side-item ${activeGuid === "_javhub" ? "active" : ""}`} onClick={onOpenJavHub}>
        <span className="side-ico">
          <IcoJavHubL size={15} strokeWidth={1.8} />
        </span>{" "}
        JavHub
        <span className="side-devtag">开发中</span>
      </div>
      {/* [lc-1779] 115 网盘：扫码登录后浏览/播放网盘媒体（直链或服务端转码） */}
      <div className={`side-item ${activeGuid === "_cloud115" ? "active" : ""}`} onClick={onOpenCloud115}>
        <span className="side-ico">
          <IcoCloudL size={15} strokeWidth={1.8} />
        </span>{" "}
        云盘接入
        <span className="side-devtag">开发中</span>
      </div>
      <div className="side-head">分类</div>
      {SIDEBAR_CATS.map((c) => {
        const cnt = sum[c.sumKey];
        return (
          <div key={c.key} className="side-item" onClick={() => onOpenCat(c)}>
            <span className="side-ico">{c.ico}</span> {c.key}
            <span className="side-count">{typeof cnt === "number" ? cnt : ""}</span>
          </div>
        );
      })}
      {/* 底部：署名卡片（点击弹出赞助支持界面）+ 快捷操作卡 */}
      <div
        className="side-userrow side-userrow-btn"
        role="button"
        tabIndex={0}
        title="赞助支持"
        aria-label="赞助支持"
        onClick={() => onOpenSponsor?.()}
        onKeyDown={(e) => {
          if (e.key === "Enter" || e.key === " ") {
            e.preventDefault();
            onOpenSponsor?.();
          }
        }}
      >
        <img className="side-avatar" src={`${import.meta.env.BASE_URL}anibox-logo-128.png`} alt="AniBox" />
        <div className="side-usermeta">
          <div className="side-user-name">{SIDEBAR_BRAND_TITLE}</div>
          <div className="side-user-server">{SIDEBAR_SPONSOR_HINT}</div>
        </div>
      </div>
      <div className={`side-actions ${cardFold ? "is-folded" : "is-expanded"}`}>
        <div className="sa-slot sa-slot-full" aria-hidden={cardFold}>
          <div className="sa-slot-inner">
            <div className="sa-full">
              <button
                type="button"
                className="sa-head"
                title="收起快捷操作"
                tabIndex={cardFold ? -1 : 0}
                onClick={() => setFold(true)}
              >
                <span>收起</span>
                <IcoChevronDownL size={14} strokeWidth={1.8} className="sa-chev-ico" />
              </button>
              <button type="button" className="sa-btn" tabIndex={cardFold ? -1 : 0} onClick={onOpenSettings}>
                <IcoGearL size={14} strokeWidth={1.8} />
                <span>设置</span>
              </button>
              <button type="button" className="sa-btn" tabIndex={cardFold ? -1 : 0} onClick={onOpenHistory}>
                <IcoClockL size={14} strokeWidth={1.8} />
                <span>观影记录</span>
              </button>
              <button
                type="button"
                className="sa-btn"
                title={feedbackUnread > 0 ? `反馈（${feedbackUnread} 条更新）` : "反馈"}
                tabIndex={cardFold ? -1 : 0}
                onClick={onOpenFeedback}
              >
                <IcoMsgL size={14} strokeWidth={1.8} />
                <span>反馈</span>
                {feedbackUnread > 0 && (
                  <span className="sa-badge" aria-label={`${feedbackUnread} 条未读反馈`}>
                    {feedbackUnread > 99 ? "99+" : feedbackUnread}
                  </span>
                )}
              </button>
              <div className="sa-ver">v{appVer}</div>
              {/* [lc-122] 数据来源署名（关于区=版本行下）：TMDB 条款强制原文 + Bangumi 署名。
                  链接与详情页外链同款（<a target=_blank>），由 Tauri 交给系统浏览器打开。 */}
              <div className="sa-attrib">
                <span>
                  This product uses the TMDB API but is not endorsed or certified by TMDB.
                </span>
                <span>
                  <a href="https://www.themoviedb.org/" target="_blank" rel="noreferrer" tabIndex={cardFold ? -1 : 0}>
                    themoviedb.org
                  </a>
                </span>
                <span>
                  数据与部分内容来自{" "}
                  <a href="https://bgm.tv/" target="_blank" rel="noreferrer" tabIndex={cardFold ? -1 : 0}>
                    Bangumi 番组计划
                  </a>
                </span>
                {/* [lc-123-rev8] 图标库开源致谢（Lucide，ISC） */}
                <span>
                  Icons by{" "}
                  <a href="https://lucide.dev" target="_blank" rel="noreferrer" tabIndex={cardFold ? -1 : 0}>
                    Lucide (ISC)
                  </a>
                </span>
              </div>
            </div>
          </div>
        </div>
        <div className="sa-slot sa-slot-icons" aria-hidden={!cardFold}>
          <div className="sa-slot-inner">
            <div className="sa-icons">
              <button type="button" className="sa-ico" title="设置" tabIndex={cardFold ? 0 : -1} onClick={onOpenSettings}>
                <IcoGearL size={15} strokeWidth={1.8} />
              </button>
              <button type="button" className="sa-ico" title="观影记录" tabIndex={cardFold ? 0 : -1} onClick={onOpenHistory}>
                <IcoClockL size={15} strokeWidth={1.8} />
              </button>
              <button
                type="button"
                className="sa-ico"
                title={feedbackUnread > 0 ? `反馈（${feedbackUnread} 条更新）` : "反馈"}
                tabIndex={cardFold ? 0 : -1}
                onClick={onOpenFeedback}
              >
                <IcoMsgL size={15} strokeWidth={1.8} />
                {feedbackUnread > 0 && (
                  <span className="sa-badge" aria-label={`${feedbackUnread} 条未读反馈`}>
                    {feedbackUnread > 99 ? "99+" : feedbackUnread}
                  </span>
                )}
              </button>
              <button
                type="button"
                className="sa-ico sa-expand"
                title="展开快捷操作"
                tabIndex={cardFold ? 0 : -1}
                onClick={() => setFold(false)}
              >
                <IcoChevronUpL size={15} strokeWidth={1.8} />
              </button>
            </div>
          </div>
        </div>
      </div>
    </aside>
  );
}

/* ────────────────────────── 设置面板（缓存 + 关于） ────────────────────────── */

/** [lc-128] 设置面板：目前两栏 —— **缓存**（上限 / 占用 / 清理）与**关于**（版本 + 署名，与侧栏
 *  关于区同一份文案）。外壳复用 Bangumi 弹层的 .ddet-mask/.ddet/.ddet-close/.ddet-hd 与 .ddet-body；
 *  内部 .set-* 全部走既有 CSS 变量（同一套深色亚克力玻璃、字体与圆角），不引入新配色。
 *  三要素对应 Rust 的三条命令：cache_stats / cache_set_limit / cache_clear
 *  （清理**同时清内存层与磁盘层**，不会出现"清了盘还留着旧图"）。 */
/** [lc-1437] 设置面板：通用 / 外观 / 账号 / 缓存 / 诊断 / 关于 六组。
 *  与 Rust 侧的分工：`get_settings`/`set_settings` 是**白名单子集**（不含密码/token），
 *  缓存那三条命令是独立的一小组；诊断三按钮走 `open_path`。 */
