# AniBox 飞牛影视与私有云全平台客户端

<p align="center">
  <a href="https://github.com/FNOSP/AniBox/releases"><img src="https://img.shields.io/badge/desktop-4.9.0-2ea44f" alt="Desktop Version" /></a>
  <a href="fpk/README.md"><img src="https://img.shields.io/badge/Web%20fpk-v2.0.6-8a6fd6" alt="Web fpk Version" /></a>
  <a href="#手机端anibox-android手机--平板--车机横屏--v220"><img src="https://img.shields.io/badge/Android-v2.20-3DDC84?logo=android&logoColor=white" alt="Android Version" /></a>
  <a href="#tv-端anibox-android-tv客厅-10-foot-影院--v110"><img src="https://img.shields.io/badge/Android%20TV-v1.1.0-00ACC1?logo=android&logoColor=white" alt="Android TV Version" /></a>
  <a href="https://tauri.app/"><img src="https://img.shields.io/badge/Tauri-2-24C8DB?logo=tauri&logoColor=white" alt="Tauri" /></a>
  <a href="https://react.dev/"><img src="https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black" alt="React" /></a>
  <a href="https://www.rust-lang.org/"><img src="https://img.shields.io/badge/Rust-2024-000000?logo=rust&logoColor=white" alt="Rust" /></a>
  <a href="https://www.fnnas.com/"><img src="https://img.shields.io/badge/%E9%A3%9E%E7%89%9B%E5%BD%B1%E8%A7%86-fnOS-056de2" alt="飞牛影视" /></a>
  <a href="https://github.com/FNOSP/AniBox/releases"><img src="https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2FFNOSP%2FAniBox%2Fbadge-data%2Fdownloads.json&query=%24.total&label=%E4%B8%8B%E8%BD%BD&suffix=%E6%AC%A1&color=2ea44f&logo=github&logoColor=white" alt="Downloads" /></a>
  <a href="https://github.com/FNOSP/AniBox/releases"><img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20fnOS%20%7C%20Android%20%7C%20Android%20TV-blue" alt="Platform" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-green" alt="License" /></a>
  <a href="https://github.com/FNOSP/AniBox/stargazers"><img src="https://img.shields.io/github/stars/FNOSP/AniBox?style=flat&logo=github&logoColor=white" alt="Stars" /></a>
  <a href="https://github.com/FNOSP/AniBox/forks"><img src="https://img.shields.io/github/forks/FNOSP/AniBox?style=flat&logo=github&logoColor=white" alt="Forks" /></a>
  <a href="https://github.com/FNOSP/AniBox/issues"><img src="https://img.shields.io/github/issues/FNOSP/AniBox?logo=github" alt="Issues" /></a>
  <a href="https://github.com/FNOSP/AniBox/commits"><img src="https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/FNOSP/AniBox/badge-data/commits.json&logo=git&logoColor=white" alt="Commits" /></a>
  <a href="https://github.com/FNOSP/AniBox/commits"><img src="https://img.shields.io/github/last-commit/FNOSP/AniBox/main?logo=git&logoColor=white" alt="Last Commit" /></a>
  <a href="https://690075.xyz"><img src="https://img.shields.io/badge/%E5%AE%98%E7%BD%91-%E5%9B%BD%E5%86%85%E9%AB%98%E9%80%9F%E4%B8%8B%E8%BD%BD-056de2" alt="Official Site" /></a>
  <a href="https://ifdian.net/a/anibox"><img src="https://img.shields.io/badge/%E7%88%B1%E5%8F%91%E7%94%B5-ifdian.net%2Fa%2Fanibox-946ce6?logo=afdian&logoColor=white" alt="爱发电" /></a>
</p>

> ### 发版频率与下载说明
>
> 由于项目更新迭代较频繁，且国内用户访问 GitHub 较困难，后续 **GitHub Releases 发版时间不固定**（较最新版本会有所推迟）。
>
> 最新版本将主要通过 **[官方网站（https://690075.xyz）](https://690075.xyz)** 以及国内**直连高速下载源**（三端应用内更新同步推送）发布，国内用户推荐优先通过官网获取最新版本。

<div align="center">

<a href="https://star-history.com/#FNOSP/AniBox&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=FNOSP/AniBox&type=Date&color=%236c9bff" />
    <img src="https://api.star-history.com/svg?repos=FNOSP/AniBox&type=Date" alt="Star History Chart" width="480" />
  </picture>
</a>

<br />

**把飞牛影视与你的私有云，变成全平台的私人影院。**

AniBox 是一款面向 **飞牛影视（fnOS）** 的开源第三方客户端，覆盖 **桌面端（Tauri 2 + Rust + React）**、**Web 端（AniBox fpk 独立端口双架构应用）**、**原生 Android 端（手机 / 平板 / 车机）** 与 **原生 Android TV 端（客厅 10-Foot 大屏影院）** 四大平台。桌面端与移动/电视端围绕「电影级自绘界面 + 强悍本地播放内核」打造，Web 端进一步集成弹幕源、IPTV 直播源、红果短剧、本地片头片尾音频指纹分析、在线源与音乐源引擎，并通过 `ABK1_` 授权码与跨网端到端加密扫码配对让四端能力互通共享。

<p align="center">
  <strong>官网（国内高速下载）</strong>：<a href="https://690075.xyz">https://690075.xyz</a> &nbsp;｜&nbsp; <strong>发布页</strong>：<a href="https://github.com/FNOSP/AniBox/releases">GitHub Releases</a> &nbsp;｜&nbsp; <strong>Web 端</strong>：<a href="#web-端anibox-fpk独立端口直连--内置五大引擎--v20">AniBox fpk</a> &nbsp;｜&nbsp; <strong>手机端</strong>：<a href="#手机端anibox-android手机--平板--车机横屏--v220">AniBox Android</a> &nbsp;｜&nbsp; <strong>TV 端</strong>：<a href="#tv-端anibox-android-tv客厅-10-foot-影院--v110">AniBox TV</a>
</p>

<p align="center">
  <a href="https://ifdian.net/a/anibox">
    <img src="https://cdn.simpleicons.org/afdian/946ce6" width="16" height="16" alt="爱发电" align="absmiddle" />
    &nbsp;<strong>爱发电赞助支持（ifdian.net/a/anibox）</strong>
  </a>
  &nbsp;—&nbsp;
  <sub>支持项目持续维护与服务器开销</sub>
</p>

</div>

> ### 重要警告与声明
>
> **本项目为个人开源作品，与飞牛影视（fnOS / 飞牛私有云）官方无任何关联、合作或背书关系。**
> - **非官方第三方客户端**：可能因服务端接口调整而出现异常，不保证长期稳定可用；基于 **AGPL-3.0** 开源，按「原样」提供、无任何担保。
> - **账号与数据安全**：登录态与本机配置均保存在本地，请仅在可信设备与网络环境下使用。
> - **内容与合规边界**：本地媒体库、网盘及第三方规则源/书源/插件内容均由用户自行提供与接入，本软件不内置、不存储、不分发任何影视或图书内容。

---

## 近期大更新速览

- **三端打通 NAS 增强服务（`ABK1_` 授权体系）**：Web 端 fpk 内置托管弹幕源、IPTV 直播源、红果短剧、本地片头片尾音频指纹分析与在线源五大引擎，桌面端与 Android 端填入授权码即可免配置共享能力、双向同步四值片头片尾区间与管理分析任务。
- **桌面端（v4.8.0）纯 Rust 迁移与大规模瘦身**：弹幕与 NAS 字幕代理全量迁入纯 Rust 并移除旧 Node 运行时依赖；升级放映厅 WebGL 水波纹幕布转场、PotPlayer 双通道整季切集追踪、Animeko 订阅源引擎与 13 条高速在线源流式先搜先现；深度拆解核心模块，**入口主 JS 从 `1,716.51 kB` 降至 `349.18 kB`（-79.7%）**、**首屏主 CSS 从 `795.31 kB` 降至 `209.05 kB`（-73.7%）**，全仓复用 `reqwest` 连接池。
- **Web 端（v2.0）五大引擎一体化与双层真全屏**：独立端口直连（默认 `22350`）与多人账号隔离模式，升级三层高精度片头片尾检测（章节直读 + 声学指纹 + 多集共识）、`danmu_api` SSE 流式聚合、IPTV 六标签工作台、`hongguo-web` 内核自动热更新与回滚，以及手机竖屏响应式与双层真全屏 Web 播放器；**首屏入口 JS 由 `1,701.89 kB` 压降至 `328.25 kB`（-80.7%）**，加固 SSRF / 路径穿越 / 并发竞争等高危隐患并开启 Gzip 静态压缩。
- **手机端（v2.0）全场景适配与能耗治理**：升级为 **手机 / 平板 / 车机** 全场景原生 Android 客户端，新增矮横屏/车机左侧液态玻璃导航栏与统一三端方向策略；拆分独立轻量 IPTV 直播播放器，补齐红果短剧、离线缓存与轻小说阅读器；修复 libmpv 音画同步并加入 4s `avsync` 看门狗，`SharedHttpClient` 统一收敛 23 处连接池、剥离 200ms 播放位置流切断整树重组，滑离轮播静置 3s 渲染帧数归 **`0`**。
- **四端更新源与安全隔离收口**：四端更新清单统一切换为腾讯 CNB 公开免鉴权静态 JSON（弃用 Gitee，仅留最新 3 个版本）；全端统一镜像准入签名与无密钥直连官方策略，确保自建镜像仅服务于官方发布包。
- **TV 端（v1.1.0）正式加入四端生态**：基于 Kotlin + Jetpack Compose + `androidx.tv:tv-material` 原生打造客厅 10-Foot 影院体验，兼容 Android 5.0+（`arm64-v8a` / `armeabi-v7a` 双架构），支持跨网 `AES-256-GCM` 端到端加密扫码配对、独立窗口模态弹窗防穿透、直播频道行尾快捷收藏、选集与跨页进度 0ms 同步以及手机扫码一键上报日志工单闭环。
- **手机端（v2.20）与双端内核同步升级**：手机端新增原生飞牛音乐模块与横屏/车机全栈适配；手机与 TV 双端统一收敛 `MpvSyncProfile` 音画同步基线消除起播 underrun、落地弹幕多源并发秒现与 NAS 内置弹幕 SSE 流式早停匹配，并加强 STRM / OpenList / 夸克直连三阶兜底与公网端口登录兼容性。

---

## 核心一：高颜值自绘界面与沉浸式交互

AniBox 彻底告别套壳网页的割裂感，用原生级自绘界面与克制的物理动效重塑私人影院体验：

### 首页「放映厅」× 经典 Misty 双轮播
- **「放映厅（Spotlight）」主舞台**：无框柔糊浅底搭配 **WebGL 水波纹幕布转场** 与波前同步封面交接，辅以物理弹簧（`linear()` Spring）视差推镜、悬浮海报立卡与透明 Logo，切换丝滑自然，离屏或切后台时自动休眠以降低 GPU 占用。
- **双风格自由切换**：保留经典 Misty 横滑满屏海报轮播，可在设置中一键切换；配合「继续观看」横排与自定义媒体库分组，打开即看。

<div align="center">
  <a href="docs/GIF/home-carousel.gif">
    <img src="docs/GIF/home-carousel.gif" width="100%" alt="【GIF 实机演示】首页「放映厅」轮播与媒体库横排（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>实机演示（GIF）：首页「放映厅」轮播与媒体库横排，若网络较慢空白请 <a href="docs/GIF/home-carousel.gif">点击直达动图</a></em></p>
</div>

### 多版式沉浸式详情页
- **三种视觉版式**：覆盖 **Polaris 全新详情**（集成媒体规格、文件路径、弹幕摘要卡与在线源面板）、**经典满幅头图** 与 **杂志风（Editorial）双栏**，满足不同审美偏好。
- **细节体验拉满**：支持**跨季选集自动定位**、**多版本切换**（如 1080p / 4K / 导演剪辑版）、演职人员入库检测、剧照灯箱，以及 **TMDB + Bangumi 本地元数据覆盖**（不改动 NAS 原文件，随时可恢复）。

<div align="center">
  <a href="docs/GIF/detail-immersive.gif">
    <img src="docs/GIF/detail-immersive.gif" width="100%" alt="【GIF 实机演示】多版式沉浸式详情页、选集定位与多版本切换（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>实机演示（GIF）：多版式沉浸式详情页、选集定位与多版本切换，若网络较慢空白请 <a href="docs/GIF/detail-immersive.gif">点击直达动图</a></em></p>
</div>

### 极速检索 × 发现五分区 × 年度报告
- **全局聚合搜索（`Ctrl + K` / `⌘ + K`）**：顶栏胶囊随时唤起，按「全部 / 电影 / 电视剧 / 直播 / 人物 / 其他」分类过滤，全键盘操作回车直达。
- **发现页五分区「发现｜追剧｜IPTV｜短剧｜社区」**：聚合 TMDB 热门、Bangumi 每日放送日历与往季番表（支持账号绑定与单集点格子）、AniList 精确时刻、**Trakt 14 日追剧日历与 92% 自动 Scrobble**、NAS 同步的 **IPTV 直播** 与 **红果短剧**，以及专治片荒的**全屏三维片库盲盒拆包**。
- **观影记录 & 年度报告**：合并服务端与本机历史，提供年/季/月/周热力图、已看/在看海报墙，并支持一键生成导出 **年度观影报告 PNG 长图**；全端 UI 统一采用 **`pqoqubbw/icons` 动态微动效图标**。

<div align="center">
  <a href="docs/GIF/discover.gif">
    <img src="docs/GIF/discover.gif" width="100%" alt="【GIF 实机演示】发现页（TMDB / Bangumi 番表 / 追剧与社区）（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>实机演示（GIF）：发现页（TMDB / Bangumi 番表 / 追剧与社区），若网络较慢空白请 <a href="docs/GIF/discover.gif">点击直达动图</a></em></p>
</div>

---

## 核心二：内置 mpv 开箱即用 × 一体播放、超分与弹幕

### 内置 mpv 开箱即用 × 一体播放窗口
- **内置 mpv 开箱即用**：Windows 版随包内置预配置完善的独立 `mpv`（集成 modernz / uosc 界面、缩略图与脚本环境），**无需手动折腾，安装即可畅享硬解与原盘播放**；不走 `--wid` 进程内嵌，100% 保留原生消息循环、右键菜单与画质扩展能力。
- **软件内一体播放窗口（默认推荐）**：点播时在主窗口原位无缝交接，由系统 DWM 原生单窗合成拖动与全屏（零双窗残影），关闭播放秒回主界面，支持 mpv **热驻留**秒开以及**底栏多版本切换**；也可按需切回传统独立窗口。
- **专业人士支持调用本机 PotPlayer**：针对习惯自定义滤镜、渲染器或专属快捷键的玩家，支持切换调用本机 **PotPlayer**，并通过随包 `potctl.exe` 自动回传播放进度，同样支持续播与连播。

### 硬件级画质增强（RTX 超分 × Anime4K × ICC）
- **NVIDIA RTX 视频增强**：原生驱动级支持 **RTX 超分辨率（VSR）** 与 **SDR→HDR（True HDR）**，通过 `d3d11vpp` 滤镜在显卡驱动内完成放大与 HDR 映射，零额外组件、实时开关生效。
- **Anime4K 与校色**：内置多种 **Anime4K** 等着色器预设与说明向导，支持一键切换画质方案与 **ICC 校色**，显著提升低码率及老旧片源观感。

### 三源弹幕聚合 × 智能跳过与外挂字幕
- **三源弹幕自动加载与平滑渲染**：整合 **弹弹play 开放平台**、**B 站弹幕（扫码登录与番名自动清洗匹配）** 与 **自建 / NAS 共享 `danmu_api`（最多 4 路故障转移）**，支持**多元聚合平台筛选、单集条数上限与关键词过滤**，并引入**帧间隔平滑器**消除弹幕抖动。
- **智能跳过片头片尾**：内置 `smart_skip` 脚本并接入 **TheIntroDB** 与 **NAS 本地音频指纹分析结果**，支持跳过按钮显隐开关与 MPV 实时双向同步，同时支持手动标记时间点。
- **NAS 外挂字幕自动挂载**：自动从服务端匹配并拉取最佳外挂字幕（`.srt` / `.ass`）挂载至主字幕轨，与弹幕副字幕轨互不冲突，并支持字幕偏好记忆。

<div align="center">
  <a href="docs/GIF/mpv-player.gif">
    <img src="docs/GIF/mpv-player.gif" width="100%" alt="【GIF 实机演示】内置 mpv 一体播放窗口、画质增强与三源弹幕（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>实机演示（GIF）：内置 mpv 一体播放窗口、画质增强与三源弹幕，若网络较慢空白请 <a href="docs/GIF/mpv-player.gif">点击直达动图</a></em></p>
</div>

---

## 更多扩展与生态支持

除上述两大核心支柱外，桌面端还提供丰富的扩展与协同能力，按需开启：

- **主流网盘与滑窗加速**：支持 **115 / 夸克 / 阿里云盘 / 百度网盘 / 123 云盘 / 光鸭盘**、**WebDAV** 以及 **Emby / Jellyfin** 媒体服务器接入；针对夸克等网盘落地 **10MiB 三并发滑窗代理**，有效缓解单线程限速并实现秒起播。
- **在线源、Animeko 与 TVBox**：内置 **13+ 高速在线源流式先搜先现**（含青空登录与多线路切换），支持 **Animeko 订阅源引擎（`web-selector` / `json-api`）**、**TVBox 单链接导入**（苹果 CMS V10 与 M3U）及 KazumiRules 规则源；桌面端同步接入 NAS 共享的 **IPTV 直播** 与 **红果短剧**（支持多维筛选与 mpv 自动连播）。
- **NAS 服务联动（`ABK1_` 授权码）**：填入 Web 端 fpk 生成的 `ABK1_` 授权码即可免配置共享 NAS 弹幕源引擎、动态 IPTV 直播源、红果短剧，并同步访问 **NAS 片头片尾分析管理页**。
- **原生全局手柄遥控**：基于 Rust `gilrs` / XInput 原生监听，在软件与 mpv / PotPlayer 前台均可使用 Xbox 标准布局手柄遥控看片，支持死区与连跳微调。
- **社区广场、工单反馈与热更新**：发现页内置讨论交流、官方动态频道、公开反馈板、项目路线图与多设备管理；支持组件级调试日志导出及前端 **覆盖层热补丁（SHA-256 校验 + 一键回滚）**。

---

## Web 端：AniBox fpk（独立端口直连 · 内置五大引擎 · v2.0）

不想在每台设备上都装客户端？AniBox 同步提供面向 **飞牛 fnOS** 的增强应用 **`AniBox fpk`**（支持 `x86_64` 与 `arm64` **双架构二合一包**）：

- **独立端口直连，零侵入可逆**：默认监听 `22350` 端口，浏览器直接登录飞牛影视账号即可使用，**对飞牛影视原文件零改动、卸载即还原**；支持 **单人直连** 与 **多人账号隔离** 两种模式（多人模式下观影记录、绑定账号、社区与反馈互不干扰）。
- **NAS 增强服务端一体化（依赖 fnOS `nodejs_v22`）**：内置五大引擎并通过 **`ABK1_` 授权码** 向桌面端与 Android 端共享能力：
  - **弹幕源引擎**：内置托管 `danmu_api`，支持 25 源可视化编排、多源渐进流式聚合（SSE 先匹先现）、独立 HTTP/SOCKS5 网络代理分流、本地弹幕上传与局域网推送。
  - **直播源引擎**：内置 `akiralereal/iptv`（139 个抓取模块、800+ 实时频道与 EPG 节目单），提供六标签管理工作台与多格式订阅出口。
  - **红果短剧引擎**：内置 `hongguo-web`，支持上游内核自动检查、实测冒烟、原子热更新与秒级回滚，数据与缓存持久化覆盖升级不丢失。
  - **片头片尾本地分析引擎**：对标 `intro-skipper` 采用三层检测（MKV/MP4 章节直读 + Chromaprint / 频谱差分声学指纹 + 多集共识），自动区分 NAS 本地硬盘与网盘/STRM 挂载，支持单集/整季手动微调、定时计划、海报网格管理页并三端共用结果。
  - **在线源引擎**：内置 16 条番剧/影视采集源、TVBox 单链接（含图片尾部 Base64 隐写）与 KazumiRules 导入、青空登录及 SSE 流式并发检索，配合带防 SSRF 护栏的同源流媒体代理。
- **mpv 风格网页播放器与手机端专属适配**：桌面浏览器可享「放映厅 / 横滑」双轮播与「影院 / 原版」详情页，播放器支持 STRM / 夸克并发滑窗直连与云端预转码流、HDR / 杜比视界自动转 SDR 色调映射、ASS（JASSUB）/ 零转码抽轨内嵌字幕 / 外挂字幕及逐帧同步与时间偏移记忆、三源弹幕渲染。针对 **手机浏览器与飞牛 App WebView** 独立适配竖屏排版、紧凑触控底栏、防误触锁屏、单击/双击/长按 2× 手势及**双层真全屏宿主壳**（飞牛 App 锁竖屏下内层 90° 旋转、弹幕与控件几何逆变换）。
- **v2.0 架构与流畅度跃升**：前后端深度分层解耦与路由级按需分包，首屏入口 JS 由 `1,701.89 kB` 降至 `328.25 kB`（**-80.7%**）；消除 WebGL / 弹幕 / Ken Burns 切后台与离屏 60fps 空转，Go 后端统一连接池与有界 LRU 缓存、加固代理与多引擎并发安全，并全面开启 Gzip 静态资源压缩。

> 更多细节见 [`fpk/README.md`](fpk/README.md)（该文档部分章节正在随独立端口架构陆续同步更新，最新功能以本节及 `fpk/manifest` 为准）。

<div align="center">
  <a href="docs/GIF/fpk.gif">
    <img src="docs/GIF/fpk.gif" width="100%" alt="【GIF 实机演示】飞牛微应用（AniBox fpk）网页端增强效果（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>实机演示（GIF）：飞牛微应用（AniBox fpk）网页端效果，若网络较慢空白请 <a href="docs/GIF/fpk.gif">点击直达动图</a></em></p>
</div>

---

## 手机端：AniBox Android（手机 · 平板 · 车机横屏 · v2.20）

把私人影院装进口袋，甚至带进座舱。AniBox 同步推出原生 **Android 客户端（Kotlin + Jetpack Compose + libmpv）**，覆盖 **手机单手竖屏、平板大屏双栏与车机横屏** 三种形态：

- **全端同源视觉、车机横屏与统一方向策略**：复刻桌面端「放映厅 / 沉浸 / 杂志」首页轮播、沉浸式详情页（TMDB / IMDb / Bangumi 三平台评分与横滑选集）、发现页与观影热力图；新增跨 Android 8–16 的原生全屏沉浸控制器 `SystemBarsController` 与矮横屏/车机自动启用的左侧液态玻璃导航栏 `SideNavRail`，统一手机/平板/车机方向决策与「播放时自动横屏」开关，全站采用顶部液态玻璃胶囊提示。
- **原生 `libmpv` 硬解 + 音画同步根治 + 片头片尾四值同步**：内嵌独立 `libmpv` 与 OpenGL ES `gpu-next` 渲染后端（显式 `ao=audiotrack,opensles`、`autosync=0` 与 4s `avsync` 看门狗），支持 Anime4K 实时超分、杜比视界/HDR 防绿屏保护、红果 MP4 优先 ExoPlayer 直通、外挂字幕自动加载与轨道记忆、画中画小窗、**5 款进度条皮肤**、**完整四值片头片尾区间高亮与 NAS 双向同步**及自建/B 站/弹弹play 三源弹幕。
- **独立轻量 IPTV 播放器、短剧、离线缓存与轻小说阅读**：新增 **IPTV 大厅与独立轻量直播播放器**（`AUTO` 优先 ExoPlayer 直通、彻底根治崩溃）、**红果短剧**（原生弹幕直拉、多维折叠筛选与 60 条按天历史）、**HLS/媒体离线下载缓存**、**Animeko 订阅源引擎与 13 条高速在线源**、**TVBox / CatVod 插件支持**，以及全新 **内置轻小说阅读器**（1:1 复刻交互动效，支持书城/书架/本地导入/多书源）。
- **零重组播放管线与能耗治理**：`SharedHttpClient` 统一收敛 23 处网络/图片/爬虫连接池，剥离 200ms 播放位置流切断整树高频重组，接入 `rememberAppStarted()` 门控治理后台 Binder 流量；滑离轮播静置 3s 渲染帧数归 **`0`**，内置流式下载与系统安装闭环，优先通过腾讯 CNB 与官网 `690075.xyz` 直链更新。

<table>
  <tr>
    <td width="25%" align="center">
      <a href="docs/pic/Android/首页.png"><img src="docs/pic/Android/首页.png" alt="AniBox 手机端首页放映厅轮播与液态玻璃导航栏" /></a>
      <br /><b>首页 · 放映厅与悬浮底栏</b>
      <br /><sub>全屏 Hero 轮播搭配透明艺术字 Logo、更新状态/集数/评分条、继续观看横滑与液态玻璃胶囊底栏</sub>
    </td>
    <td width="25%" align="center">
      <a href="docs/pic/Android/详情页.png"><img src="docs/pic/Android/详情页.png" alt="AniBox 手机端沉浸式详情页与三平台评分" /></a>
      <br /><b>详情页 · 三源评分与选集</b>
      <br /><sub>沉浸头图配 TMDB / IMDb / Bangumi 三平台评分徽章、一键续播主按钮与带剧照简介的横滑选集卡</sub>
    </td>
    <td width="25%" align="center">
      <a href="docs/pic/Android/发现页.png"><img src="docs/pic/Android/发现页.png" alt="AniBox 手机端发现页精选流与热门排行榜" /></a>
      <br /><b>发现页 · 精选流与热门榜</b>
      <br /><sub>精选流轮播、每日新番放送与高级检索三页签联动，实时呈现今日剧集、电影与热门动漫榜单</sub>
    </td>
    <td width="25%" align="center">
      <a href="docs/pic/Android/详情页二.png"><img src="docs/pic/Android/详情页二.png" alt="AniBox 手机端 Bangumi 评分分布与短评讨论区" /></a>
      <br /><b>社区 · 评分分布与短评</b>
      <br /><sub>直出 Bangumi 1–10 分柱状分布与全站排名，无缝衔接 AniBox 站内讨论区写评价与番组短评</sub>
    </td>
  </tr>
</table>

<div align="center">
  <a href="docs/pic/Android/播放器.png">
    <img src="docs/pic/Android/播放器.png" width="92%" alt="AniBox 手机端 libmpv 播放器、Anime4K 超分与硬件加速弹幕" />
  </a>
  <p><b>原生 libmpv 播放器 · Anime4K 超分 + 硬件加速弹幕</b><br /><sub>内嵌独立 libmpv 与 OpenGL ES gpu-next 渲染后端，支持 Anime4K Fast / HQ 实时超分、数千条弹幕同屏丝滑滚动、单指手势快进/亮度/音量、清晰度切换与画中画小窗</sub></p>
</div>

---

## TV 端：AniBox Android TV（客厅 10-Foot 影院 · v1.1.0）

专为客厅 3 米大屏与遥控器交互原生打造的 **Android TV 客户端（Kotlin + Jetpack Compose + `androidx.tv:tv-material` + libmpv / ExoPlayer）**，兼容 `arm64-v8a` / `armeabi-v7a` 双架构，最低支持 **Android 5.0（API 21）**：

- **10-Foot 影院视觉与全向遥控器焦点体系**：全站统一浅灰半透玻璃材质、160×90 预模糊氛围底图与 `pqoqubbw/icons` 动态图标体系；顶部悬浮玻璃导航栏集成「首页 / 发现 / 直播 / 短剧 / 搜索 / 我的」方向键移焦即刻切页；所有模态弹窗与播放报错卡片均使用独立 `Dialog` 窗口彻底隔离底层抢焦。
- **跨网端到端加密扫码登录与手机端一键配对**：支持「AniBox 手机端扫码直连」与手动填写服务器；扫码采用 `AES-256-GCM` 端到端加密动态一次性二维码（10 分钟有效、阅后即焚），手机 5G 或不同 Wi-Fi 均可扫码一键向电视端同步飞牛登录态、NAS 增强服务（`ABK1_` 授权）、IPTV 直播源与在线影视源清单。
- **双引擎播放器、AFR 帧率匹配与多源流式弹幕**：Android 8.0+ 支持 `libmpv` 与 `ExoPlayer` 双内核、Anime4K 实时超分、音频直通透传与 **AFR 自动刷新率匹配**（严格锁定原物理分辨率绝不降 4K）；Android 5.0–7.1 自动启用 ExoPlayer 硬解兼容与 Conscrypt 现代 TLS/CA 补丁。支持 `MpvSyncProfile` 音画同步基线、NAS 内置弹幕 SSE 流式早停匹配与智能片头片尾自动跳过。
- **直播频道快捷收藏、跨页进度 0ms 同步与自动排障**：直播频道抽屉每行尾部内置独立可聚焦心形收藏钮（右键直达、支持连续收藏），并支持长按 OK / `Menu` / `Bookmark` 键原地收藏；新增 `TvPlaybackSyncBus` 实现退出播放后进度 0ms 同步详情页与首页续播；内置自动报错日志检验中心，闪退后弹出播放安全保护并支持手机扫码一键上报工单。

<table>
  <tr>
    <td width="50%" align="center">
      <a href="docs/pic/TV/首页.png"><img src="docs/pic/TV/首页.png" alt="AniBox TV 端首页放映厅轮播与悬浮导航栏" /></a>
      <br /><b>首页 · 放映厅与悬浮玻璃导航</b>
      <br /><sub>10-Foot 沉浸海报舞台、透明艺术字 Logo、2:3 海报立卡与一键续播控制台</sub>
    </td>
    <td width="50%" align="center">
      <a href="docs/pic/TV/详情页.png"><img src="docs/pic/TV/详情页.png" alt="AniBox TV 端沉浸详情页与选集列表" /></a>
      <br /><b>详情页 · 三源评分与横向选集</b>
      <br /><sub>TMDB / IMDb 评分徽章、分辨率规格标签、一键继续播放与横排选集条</sub>
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <a href="docs/pic/TV/发现页.png"><img src="docs/pic/TV/发现页.png" alt="AniBox TV 端发现页今日焦点趋势与热门排行榜" /></a>
      <br /><b>发现页 · 焦点趋势与热门榜单</b>
      <br /><sub>精选流、每日新番与分类检索三分区联动，实时呈现热门剧集、电影与动漫榜单</sub>
    </td>
    <td width="50%" align="center">
      <a href="docs/pic/TV/直播.png"><img src="docs/pic/TV/直播.png" alt="AniBox TV 端 IPTV 直播大厅与分类频道墙" /></a>
      <br /><b>直播 · IPTV 大厅与快捷收藏</b>
      <br /><sub>自动同步 NAS 直播源与自定义 M3U，支持分组筛选、多线路容灾与遥控器一键收藏</sub>
    </td>
  </tr>
</table>

---

## 安装与上手

### 1. 下载与更新通道

国内用户推荐优先前往 **[官网 690075.xyz](https://690075.xyz)** 获取 **腾讯 CNB 国内满速直链**（三端应用内更新同样采用「腾讯 CNB 静态清单 → 自建官网/镜像 → GitHub Releases 兜底」策略），也可前往 **[GitHub Releases](https://github.com/FNOSP/AniBox/releases)** 下载对应平台版本：

| 平台 | 包格式 | 说明 |
| --- | --- | --- |
| **Windows 10 / 11 (x64)** | `.exe` (NSIS 安装包) | 内置随包 `mpv.exe`、`portable_config`、`proxy.exe` 与运行组件，开箱即用。 |
| **macOS** | `.dmg` (`_aarch64` / `_x64`) | Apple Silicon 请选 `_aarch64.dmg`，Intel 请选 `_x64.dmg`。 |
| **飞牛 fnOS (NAS)** | `.fpk` (`all` 双架构合一) | 独立端口直连（默认 `22350`），内置五大引擎，依赖 fnOS `nodejs_v22`。 |
| **Android (手机 / 平板 / 车机)** | `.apk` (`arm64-v8a`) | 原生 Android 客户端（Android 8.0+），内置 `libmpv` 硬解与音乐模块，支持应用内更新。 |
| **Android TV (智能电视 / 盒子)** | `.apk` (`arm64-v8a` / `armeabi-v7a`) | 原生 TV 端（Android 5.0+），10-Foot 遥控器交互、跨网扫码配对与双内核播放。 |
| **热补丁** | `-hotfix` | 桌面端「设置 → 关于与维护」在线获取，无需重装全量包。 |

<details>
<summary><b>macOS 用户首次安装必读（Gatekeeper / 本地网络权限 / mpv 准备）</b></summary>

1. **架构区分**：M 系列芯片选择 `_aarch64.dmg`，Intel 芯片选择 `_x64.dmg`。
2. **解除系统拦截**：安装包未做 Apple Developer ID 公证，首次打开若提示「已损坏」，请在终端执行：
   ```bash
   sudo xattr -rd com.apple.quarantine /Applications/AniBox.app
   ```
   或在「系统设置 → 隐私与安全性」中点击「仍要打开」。
3. **macOS 15 Sequoia 及以上无法连接局域网 NAS**：需在「系统设置 → 隐私与安全性 → 本地网络」中允许 `AniBox`。若开关已打开仍报无法连接（覆盖安装导致缓存错乱），请先关闭再打开开关，或终端执行：
   ```bash
   tccutil reset LocalNetwork com.anibox.app
   ```
4. **播放依赖**：macOS 版安装包不含 mpv，请先执行 `brew install mpv`，或在「设置 → 播放与画质」中手动指定 mpv 路径。

</details>

<details>
<summary><b>Windows 运行环境说明（WebView2 Runtime）</b></summary>

AniBox 在 Windows 上依赖 **Microsoft Edge WebView2 Runtime（≥ 109）**，缺失时应用可能无法启动或白屏：
- 安装包已内置联网自动检测与安装兜底（`downloadBootstrapper`）。
- 如遇完全无法启动，可前往微软官方下载并安装 [WebView2 Evergreen Bootstrapper](https://go.microsoft.com/fwlink/p/?LinkId=2124703)（约 1.8 MB）。

</details>

### 2. 登录与配置目录

- **宽容地址输入 & 游客模式**：NAS 地址支持 `192.168.1.10:18888` 等裸 IP 写法（自动补全协议与端口），同时支持 **FN Connect / FNID** 等连接方式；暂不连接 NAS 也可直接进入体验发现页、资源聚合与社区等功能。
- **本机配置落盘**：Windows 位于 `%APPDATA%\com.anibox.app\`（含 `config.json`、`cache/`、`history.json`、`metadata_overrides.json` 等）。
  > `config.json` 在勾选「记住密码」或绑定账号后可能含本机明文凭据，切勿分享或上传该文件。

---

## 技术栈与本地构建

### 三端核心架构

| 层级 | 技术选型与实现 |
| --- | --- |
| **桌面壳与后端** | **Tauri 2**（Rust 2024 edition） |
| **桌面前端界面** | **React 19 + TypeScript + Vite**，[`pqoqubbw/icons`](https://github.com/pqoqubbw/icons) 动态图标（Lucide 弹簧微动效兜底），按路由懒加载拆包与分层原生 CSS |
| **桌面视频播放** | 独立 `mpv.exe` + 命名管道 IPC（JSON 行协议），支持一体窗口引擎与热驻留；可选本机 PotPlayer |
| **画质与脚本** | `portable_config` 集成 uosc / modernz、Anime4K 着色器、NVIDIA RTX VSR / HDR、`smart_skip` |
| **本地中转与代理** | Go `proxy.exe`（NAS 拉流中转、夸克 10MiB 三并发滑窗代理）、多源弹幕聚合与网盘直链续签 |
| **Web 端（fpk）** | **React + TypeScript + Vite**（`fpk/webapp`）+ **Go 后端**（`fpk/src/go`）+ `nodejs_v22` 托管弹幕 / IPTV / 红果短剧三大引擎 |
| **Android / Android TV 端** | **Kotlin + Jetpack Compose + Material 3 / `tv-material` + libmpv / ExoPlayer**，共享 `core-*` 模块化架构 |
| **自定义协议与元数据** | `fntvimg`（三级图片缓存代理）、`fntvweb`（热补丁覆盖层）；Bangumi、TMDB、AniList GraphQL、Trakt OAuth & Scrobble |

### 本地开发与构建

```bash
# 1. 克隆仓库并安装前端依赖
git clone https://github.com/FNOSP/AniBox.git
cd AniBox
npm install

# 2. 启动桌面端开发模式
npm run tauri dev

# 3. 仅构建前端 / 跑 Rust 单元测试
npm run build
cargo test --manifest-path src-tauri/Cargo.toml

# 4. 构建安装包（需本地提前准备 third_party/fntv-mpv 与 third_party/proxy，见下方说明）
npm run tauri build
```

> **资源、密钥与自行构建（Fork）说明**：
> - `third_party/` 目录下的 `mpv.exe`、`portable_config`、`proxy.exe` 等二进制组件不入库；发布打包前由 `tools/stage-bundle-resources.mjs` 裁剪并暂存至打包资源目录。
> - 仓库不包含任何明文密钥、token 或自建镜像准入密钥；相关凭据仅通过构建期环境变量或本地 `secrets/*.local` 注入。
> - **第三方自行构建 / Fork 行为**：由本仓库自行构建且未注入官方镜像准入密钥的客户端，无法且不会调用官方维护的 `*.690075.xyz` 镜像与自有托管服务（社区 / 反馈 / 统计 / 镜像加速均自动禁用或跳过）；TMDB、Bangumi、Trakt 等第三方数据源将自动直连对应官方 API，个人飞牛 NAS、网盘、在线源与本地播放等核心功能不受影响。

<details>
<summary><b>仓库目录结构一览</b></summary>

```text
AniBox/
├── src/                           # 桌面前端（React 19 + TypeScript，按路由与样式懒加载拆分）
│   ├── components/                # home / discover / library / detail / history / cloud115 /
│   │                              # webrs / community / feedback / settings / icons (pqoqubbw) ...
│   ├── hooks/                     # 手柄、刷新、二维码登录等自定义 Hooks
│   ├── lib/                       # API 封装、焦点导航、自适应取色、主题与缓存工具
│   └── styles/                    # 分层样式表（非首屏样式随路由按需下沉）
├── src-tauri/                     # 桌面端 Rust 核心后端
│   ├── src/                       # fnapi / authx / mpv / mpv_integrated / potplayer_track / rtx /
│   │                              # nas_subtitle / cloud* / emby / webdav / webrs / sorani / bgm /
│   │                              # tmdb / trakt* / danmaku* / duanju / iptv / update / community ...
│   └── tauri.conf.json            # Tauri 窗口与打包配置
├── fpk/                           # 飞牛 fnOS 独立端口 Web 应用（AniBox fpk，双架构）
│   ├── webapp/                    # Web 端独立前端源码（React + Vite + 手机竖屏/真全屏适配）
│   └── src/go/                    # Go 后端服务（代理、鉴权、片头片尾分析、在线源、三大引擎托管）
├── android/                       # 原生 Android & TV 客户端（Kotlin + Jetpack Compose + libmpv）
│   ├── app-mobile/                # 手机 / 平板 / 车机横屏主应用（含音乐 / IPTV / 短剧 / 离线 / 小说）
│   ├── app-tv/                    # Android TV 客厅 10-Foot 主应用（遥控器焦点 / 扫码配对 / 直播 / 短剧）
│   └── core-{model,network,danmaku,player,tvbox}/  # 四端共享核心模块
├── docs/                          # 文档与实机截图（docs/pic/、docs/GIF/）
├── tools/                         # 构建辅助、资源裁剪与发版脚本
├── THIRD_PARTY_NOTICES.md         # 随包第三方组件归属与许可声明
├── PRIVACY.md                     # 隐私与数据流向说明
└── LICENSE                        # GNU AGPL-3.0
```

</details>

---

## 版权、合规与特别感谢

> 本节是发布与二次分发时必须保留的声明。若你修改并分发 AniBox，请同时保留本节、`LICENSE` 与 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

### 开源许可证（AGPL-3.0）

- AniBox 基于 **GNU Affero General Public License v3.0（AGPL-3.0）** 开源，完整条款见 [`LICENSE`](LICENSE)。
- 衍生分发或通过网络提供服务时（AGPL-3.0 第 13 条），须以 AGPL-3.0 开放对应源代码，并保留原始版权及 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 声明。

### 数据源与第三方组件声明

- **TMDB**：**This product uses the TMDB API but is not endorsed or certified by TMDB.** 数据与图片来自 [The Movie Database (TMDB)](https://www.themoviedb.org/)。
- **Trakt**：AniBox uses Trakt but is not endorsed or certified by Trakt. 数据流向与隐私说明见 [`PRIVACY.md`](PRIVACY.md)。
- **Bangumi & AniList**：番组条目、剧集、角色与评论数据来自 [Bangumi 番组计划](https://bgm.tv/)；放送时刻来自 [AniList](https://anilist.co/) 官方 GraphQL API。
- **弹幕数据**：弹幕数据来自 [弹弹play 开放平台（Dandanplay）](https://www.dandanplay.com/)，遵循其开放 API 条款与署名要求；支持 B 站弹幕链路及 [huangxd-/danmu_api](https://github.com/huangxd-/danmu_api)（AGPL-3.0，Web 端 fpk 可内置托管并供三端共享，桌面端也可连接自建地址）。
- **播放内核与图标**：使用来自 [Yaozhil/mpv-Yaozhi](https://github.com/Yaozhil/mpv-Yaozhi) 的第三方预编译 [mpv](https://github.com/mpv-player/mpv)（非本项目构建，版权归 mpv 项目及构建者所有，遵循 GPL/LGPL）；播放器脚本与界面使用 [uosc](https://github.com/tomasklaen/uosc)、[uosc_danmaku](https://github.com/Tony15246/uosc_danmaku)、[Anime4K](https://github.com/bloc97/Anime4K) 等开源组件；[PotPlayer](https://potplayer.daum.net/) 为第三方专有软件，仅调用用户本机版本、不随包分发；全端动态 UI 图标体系采用 [`pqoqubbw/icons`](https://github.com/pqoqubbw/icons)。
- **在线资源、IPTV、短剧与书源合规边界**：在线检索与播放仅提供解析与播放能力，内容全部由用户自行接入的第三方规则（如 [Predidit/KazumiRules](https://github.com/Predidit/KazumiRules) 社区格式、TVBox 插件或小说书源）或资源站提供，本软件不内置、不运营、不托管任何内容站点；Web 端内置 IPTV 直播聚合引擎基于 [akiralereal/iptv](https://github.com/akiralereal/iptv)（GPL-3.0），Web 端内置短剧引擎基于 [sunnysky123/hongguo-web](https://github.com/sunnysky123/hongguo-web)（MIT），桌面端随包短剧模块与其余第三方组件许可详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。
- **商标声明**：「飞牛影视」「fnOS」「飞牛私有云」等名称与商标归其各自权利人所有。AniBox 为独立第三方客户端，与飞牛官方无任何隶属、合作或背书关系。

### 反馈与交流

- **应用内反馈**：侧栏「反馈」入口可直接提交工单与脱敏日志，无需离开客户端。
- **官网与交流**：[https://690075.xyz](https://690075.xyz) &nbsp;｜&nbsp; QQ 交流群：**823166605** &nbsp;｜&nbsp; [爱发电支持](https://ifdian.net/a/anibox)
- **参与贡献**：欢迎提交 Issue 与 Pull Request；提交前请确保 `npm run build` 与 `cargo test --manifest-path src-tauri/Cargo.toml` 通过，切勿提交密钥、本地状态或个人数据。

<p align="center">
  <sub>AniBox · 基于 AGPL-3.0 开源 · 仅供个人学习与自用</sub>
</p>
