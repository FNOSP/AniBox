# AniBox · 飞牛影视与私有云全能桌面客户端

<p align="center">
  <a href="https://github.com/FNOSP/AniBox/releases"><img src="https://img.shields.io/badge/version-4.7.0-2ea44f" alt="Version" /></a>
  <a href="https://tauri.app/"><img src="https://img.shields.io/badge/Tauri-2-24C8DB?logo=tauri&logoColor=white" alt="Tauri" /></a>
  <a href="https://react.dev/"><img src="https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black" alt="React" /></a>
  <a href="https://www.rust-lang.org/"><img src="https://img.shields.io/badge/Rust-2024-000000?logo=rust&logoColor=white" alt="Rust" /></a>
  <a href="https://www.fnnas.com/"><img src="https://img.shields.io/badge/%E9%A3%9E%E7%89%9B%E5%BD%B1%E8%A7%86-fnOS-056de2" alt="飞牛影视" /></a>
  <a href="fpk/README.md"><img src="https://img.shields.io/badge/%E7%BD%91%E9%A1%B5%E7%89%88-AniBox%20fpk-8a6fd6" alt="网页版" /></a>
  <a href="#-手机端anibox-android原生移动端--平板适配"><img src="https://img.shields.io/badge/Android-v1.27-3DDC84?logo=android&logoColor=white" alt="Android" /></a>
  <a href="https://github.com/FNOSP/AniBox/releases"><img src="https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Fraw.githubusercontent.com%2FFNOSP%2FAniBox%2Fbadge-data%2Fdownloads.json&query=%24.total&label=%E4%B8%8B%E8%BD%BD&suffix=%E6%AC%A1&color=2ea44f&logo=github&logoColor=white" alt="Downloads" /></a>
  <a href="https://github.com/FNOSP/AniBox/releases"><img src="https://img.shields.io/badge/platform-Windows%20%7C%20macOS%20%7C%20Linux%20%7C%20Android-blue" alt="Platform" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-AGPL--3.0-green" alt="License" /></a>
  <a href="https://github.com/FNOSP/AniBox/stargazers"><img src="https://img.shields.io/github/stars/FNOSP/AniBox?style=flat&logo=github&logoColor=white" alt="Stars" /></a>
  <a href="https://github.com/FNOSP/AniBox/forks"><img src="https://img.shields.io/github/forks/FNOSP/AniBox?style=flat&logo=github&logoColor=white" alt="Forks" /></a>
  <a href="https://github.com/FNOSP/AniBox/issues"><img src="https://img.shields.io/github/issues/FNOSP/AniBox?logo=github" alt="Issues" /></a>
  <a href="https://github.com/FNOSP/AniBox/commits"><img src="https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/FNOSP/AniBox/badge-data/commits.json&logo=git&logoColor=white" alt="Commits" /></a>
  <a href="https://github.com/FNOSP/AniBox/commits"><img src="https://img.shields.io/github/last-commit/FNOSP/AniBox/main?logo=git&logoColor=white" alt="Last Commit" /></a>
  <a href="https://gitee.com/YDMY007/fntv-plus"><img src="https://img.shields.io/badge/Gitee-mirror-F47040?logo=gitee&logoColor=white" alt="Gitee" /></a>
  <a href="https://ifdian.net/a/anibox"><img src="https://img.shields.io/badge/%E7%88%B1%E5%8F%91%E7%94%B5-ifdian.net%2Fa%2Fanibox-946ce6?logo=afdian&logoColor=white" alt="爱发电" /></a>
</p>

<div align="center">

<a href="https://star-history.com/#FNOSP/AniBox&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=FNOSP/AniBox&type=Date&color=%236c9bff" />
    <img src="https://api.star-history.com/svg?repos=FNOSP/AniBox&type=Date" alt="Star History Chart" width="480" />
  </picture>
</a>

<br />

**把飞牛影视与你的私有云，变成桌面上的私人影院。**

AniBox 是一款基于 **Tauri 2 + Rust + React** 打造的飞牛影视（fnOS）第三方客户端：以**电影级自绘界面与动效**为核心，搭配**内置开箱即用的独立 mpv 播放引擎**（RTX 超分、Anime4K、三源弹幕、一体播放窗口），并延伸支持主流网盘 / Emby / WebDAV 等多元媒体接入；同时提供 **飞牛微应用（AniBox fpk）** 与 **原生 Android 手机/平板客户端（Jetpack Compose + libmpv）**，在电脑、NAS 网页端与移动端均能享受一致的私人影院体验。

<p align="center">
  🌐 <strong>官网（国内高速下载）</strong>：<a href="https://690075.xyz">https://690075.xyz</a> &nbsp;｜&nbsp; 📦 <strong>发布页</strong>：<a href="https://github.com/FNOSP/AniBox/releases">GitHub Releases</a> &nbsp;｜&nbsp; 🟣 <strong>微应用</strong>：<a href="fpk/README.md">AniBox fpk</a> &nbsp;｜&nbsp; 📱 <strong>手机端</strong>：<a href="#-手机端anibox-android原生移动端--平板适配">AniBox Android</a>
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

> ### ⚠️ 重要警告与声明
>
> **本项目为个人开源作品，与飞牛影视（fnOS / 飞牛私有云）官方无任何关联、合作或背书关系。**
> - **非官方第三方客户端**：可能因服务端接口调整而出现异常，不保证长期稳定可用；基于 **AGPL-3.0** 开源，按「原样」提供、无任何担保。
> - **账号与数据安全**：登录态与本机配置均保存在本地，请仅在可信设备与网络环境下使用。
> - **内容与合规边界**：本地媒体库、网盘及第三方规则源内容均由用户自行提供与接入，本软件不内置、不存储、不分发任何影视内容。

---

## ✨ 核心一：高颜值自绘界面与沉浸式交互

AniBox 最核心的竞争力，是彻底告别套壳网页的割裂感，用原生桌面级自绘界面与物理动效重塑家庭影院体验：

### 首页「放映厅」× 经典 Misty 双轮播
- **「放映厅（Spotlight）」主舞台**：无框柔糊浅底搭配物理弹簧（`linear()` Spring）视差推镜，悬浮海报立卡配透明 Logo 与右侧竖排进度点，前景切换丝滑回弹。
- **双风格自由切换**：保留经典 Misty 横滑满屏海报轮播，可在设置中一键切换；配合「继续观看」横排与自定义媒体库分组，打开即看。

<div align="center">
  <a href="docs/GIF/home-carousel.gif">
    <img src="docs/GIF/home-carousel.gif" width="100%" alt="【GIF 实机演示】首页「放映厅」轮播与媒体库横排（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>🎬 实机演示（GIF）：首页「放映厅」物理弹簧轮播与媒体库横排 · 若网络较慢空白请 <a href="docs/GIF/home-carousel.gif">点击直达动图</a></em></p>
</div>

### 多版式沉浸式详情页
- **三种视觉版式**：覆盖 **Polaris 全新详情**（集成媒体规格、文件路径、弹幕摘要卡等）、**经典满幅头图** 与 **杂志风（Editorial）双栏**，满足不同审美偏好。
- **细节体验拉满**：支持**跨季选集自动定位**、**多版本切换**（如 1080p / 4K / 导演剪辑版）、演职人员入库检测、剧照灯箱，以及 **TMDB + Bangumi 本地元数据覆盖**（不改动 NAS 原文件，随时可恢复）。

<div align="center">
  <a href="docs/GIF/detail-immersive.gif">
    <img src="docs/GIF/detail-immersive.gif" width="100%" alt="【GIF 实机演示】多版式沉浸式详情页、选集定位与多版本切换（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>🎬 实机演示（GIF）：多版式沉浸式详情页、选集定位与多版本切换 · 若网络较慢空白请 <a href="docs/GIF/detail-immersive.gif">点击直达动图</a></em></p>
</div>

### 极速检索 × 发现追剧 × 年度报告
- **全局聚合搜索（`Ctrl + K` / `⌘ + K`）**：顶栏胶囊随时唤起，按「全部 / 电影 / 电视剧 / 直播 / 人物 / 其他」分类过滤，全键盘操作回车直达。
- **发现页「发现｜追剧｜社区」**：聚合 TMDB 热门、Bangumi 每日放送日历与往季番表（支持账号绑定与单集点格子）、AniList 精确时刻、**Trakt 14 日追剧日历与 92% 自动 Scrobble**，以及专治片荒的**全屏三维片库盲盒拆包**。
- **观影记录 & 年度报告**：合并服务端与本机历史，提供年/季/月/周热力图、已看/在看海报墙，并支持一键生成导出 **年度观影报告 PNG 长图**。

<div align="center">
  <a href="docs/GIF/discover.gif">
    <img src="docs/GIF/discover.gif" width="100%" alt="【GIF 实机演示】发现页（TMDB / Bangumi 番表 / 追剧与社区）（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>🎬 实机演示（GIF）：发现页（TMDB / Bangumi 番表 / 追剧与社区） · 若网络较慢空白请 <a href="docs/GIF/discover.gif">点击直达动图</a></em></p>
</div>

---

## 🎬 核心二：内置 mpv 开箱即用 × 一体播放、超分与弹幕

### 内置 mpv 开箱即用 × 一体播放窗口
- **内置 mpv 开箱即用**：Windows 版随包内置预配置完善的独立 `mpv`（集成 modernz / uosc 界面、缩略图与脚本环境），**无需任何手动折腾，安装即可畅享硬解与原盘播放**；不走 `--wid` 进程内嵌，100% 保留原生消息循环、右键菜单与画质扩展能力。
- **软件内一体播放窗口（默认推荐）**：点播时在主窗口原位无缝交接，由系统 DWM 原生单窗合成拖动与全屏（零双窗残影），关闭播放秒回主界面，并支持 mpv **热驻留**实现二次点播秒开；也可按需切回传统独立窗口。
- **专业人士支持调用本机 PotPlayer**：针对习惯自定义滤镜、渲染器或专属快捷键的专业玩家，支持在设置中切换调用本机 **PotPlayer**，并通过随包 `potctl.exe` 自动回传播放进度，同样支持续播与连播。

### 硬件级画质增强（RTX 超分 × Anime4K × ICC）
- **NVIDIA RTX 视频增强**：原生驱动级支持 **RTX 超分辨率（VSR）** 与 **SDR→HDR（True HDR）**，通过 `d3d11vpp` 滤镜在显卡驱动内完成放大与 HDR 映射，零额外组件、实时开关生效。
- **Anime4K 与校色**：内置多种 **Anime4K** 等着色器预设与说明向导，支持一键切换画质方案与 **ICC 校色**，显著提升低码率及老旧片源观感。

### 三源弹幕聚合 × 智能跳过与外挂字幕
- **三源弹幕自动加载**：本地轻量弹幕 shim 驱动，整合 **弹弹play 开放平台**、**B 站弹幕（扫码登录与番名自动清洗匹配）** 与 **自建 `danmu_api`（最多 4 路故障转移）**，支持关键词/规则过滤。
- **智能跳过片头片尾**：内置 `smart_skip` 脚本并接入 **TheIntroDB**，自动识别并跳过 OP / ED，同时支持手动标记时间点。
- **NAS 外挂字幕自动挂载**：针对代理流媒体无法自动加载同目录字幕的痛点，自动从服务端匹配并拉取最佳外挂字幕（`.srt` / `.ass`）挂载至主字幕轨，与弹幕副字幕轨互不冲突，并支持字幕偏好记忆。

<div align="center">
  <a href="docs/GIF/mpv-player.gif">
    <img src="docs/GIF/mpv-player.gif" width="100%" alt="【GIF 实机演示】内置 mpv 一体播放窗口、画质增强与三源弹幕（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>🎬 实机演示（GIF）：内置 mpv 一体播放窗口、画质增强与三源弹幕 · 若网络较慢空白请 <a href="docs/GIF/mpv-player.gif">点击直达动图</a></em></p>
</div>

---

## 🧩 更多扩展与生态支持

除上述两大核心支柱外，AniBox 还提供了丰富的周边扩展能力，按需开启、开箱可用：

- **主流网盘与多源接入**：除飞牛影视外，亦顺带支持 **115 / 夸克 / 阿里云盘 / 百度网盘 / 123 云盘 / 光鸭盘**、**WebDAV** 以及 **Emby / Jellyfin** 媒体服务器接入，统一界面浏览与播放。
- **全网资源、TVBox、IPTV 与短剧**：内置 PanHub 全网资源聚合搜索与站点导航；支持 **TVBox 单链接导入**（自动提取苹果 CMS V10 采集源与 M3U 直播源）及 KazumiRules 规则源；提供聚合 IPTV 直播与独立竖屏短剧模式。
- **原生全局手柄遥控**：基于 Rust `gilrs` / XInput 原生监听，在软件与 mpv / PotPlayer 前台均可使用 Xbox 标准布局手柄遥控看片，支持死区与连跳微调。
- **社区广场、工单反馈与热更新**：发现页内置讨论交流、**官方动态频道**（类 TG 推送）、公开反馈板、**项目路线图（Roadmap）** 与多设备管理；支持组件级调试日志导出及前端 **热补丁（SHA-256 校验 + 一键回滚）**。

---

## 🌐 飞牛微应用：AniBox fpk（装上网页即享 95%+ 核心功能）

不想在每台设备上都装客户端？AniBox 同步提供面向 **飞牛 fnOS** 的增强微应用 **`AniBox fpk`**（支持 `x86_64` 与 `arm64`）：

- **装一次，全端网页直享**：在 fnOS 应用中心安装一次 `.fpk`，无论电视、平板、手机还是电脑，打开浏览器进入飞牛影视网页端，即可**直接享受桌面端 95% 以上的主打核心功能**（全屏 Hero 轮播、沉浸式详情、TMDB / Bangumi 元数据聚合、网页弹幕、片头片尾跳过、观影记录热力图与年度报告等）。
- **零侵入、安全可逆**：对飞牛影视应用本体文件**零改动**，卸载微应用即刻完全还原；桌面端与微应用共用同一套核心增强体验并随主仓库同步演进。
- **完整图文与安装教程**：请前往 **[fpk/README.md](fpk/README.md)** 查看实机截图与使用指南。

<div align="center">
  <a href="docs/GIF/fpk.gif">
    <img src="docs/GIF/fpk.gif" width="100%" alt="【GIF 实机演示】飞牛微应用（AniBox fpk）网页端增强效果（若未自动加载，请点击查看原图）" />
  </a>
  <p><em>🎬 实机演示（GIF）：飞牛微应用（AniBox fpk）网页端增强 · 若网络较慢空白请 <a href="docs/GIF/fpk.gif">点击直达动图</a></em></p>
</div>

---

## 📱 手机端：AniBox Android（原生移动端 & 平板适配）

把私人影院装进口袋，随时开看！AniBox 同步推出专为触屏与移动场景从零编写的原生 **Android 客户端（Kotlin + Jetpack Compose + libmpv）**，兼顾手机单手握持与平板大屏双栏自适应布局：

- **全端同源视觉与交互**：1:1 复刻桌面端「放映厅 / 沉浸 / 杂志」首页轮播、沉浸式详情页（TMDB / IMDb / Bangumi 三平台评分与横滑选集）、发现页（追剧日历与全息 3D 片库盲盒）及观影热力图统计。
- **原生 libmpv 硬解 + Anime4K + 三源弹幕**：内嵌独立 libmpv 与 OpenGL ES `gpu-next` 渲染后端，支持 Anime4K 实时超分、杜比视界/HDR 防绿屏保护、外挂字幕（`jpsc`/`jptc`/中文）自动加载、字号与轨道记忆、画中画小窗及自建/B 站/弹弹play 三源弹幕。
- **浅蓝液态玻璃应用内更新**：内置流式下载与系统安装闭环，优先通过官网与腾讯 CNB 国内满速直链更新。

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

## 📦 安装与上手

### 1. 下载预编译版本（推荐）

国内用户推荐优先前往 **[官网 690075.xyz](https://690075.xyz)** 使用 **腾讯 CNB 国内高速直链** 下载，也可前往 **[GitHub Releases](https://github.com/FNOSP/AniBox/releases)** 获取对应平台最新版本：

| 平台 | 包格式 | 说明 |
| --- | --- | --- |
| **Windows 10 / 11 (x64)** | `.exe` (NSIS 安装包) | 内置随包 `mpv.exe`、`portable_config`、`proxy.exe` 与运行组件，开箱即用。 |
| **macOS** | `.dmg` (`_aarch64` / `_x64`) | Apple Silicon 请选 `_aarch64.dmg`，Intel 请选 `_x64.dmg`。 |
| **飞牛 fnOS (NAS)** | `.fpk` (`all` 双架构合一) | 网页端增强微应用，详见 [`fpk/README.md`](fpk/README.md)。 |
| **Android (手机 / 平板)** | `.apk` (`arm64-v8a`) | 原生 Android 客户端（Android 8.0+），内置 libmpv 硬解与三源弹幕，支持应用内更新。 |
| **热补丁** | `-hotfix` | 通过桌面端「设置 → 关于与维护」在线获取，无需重装全量包。 |

<details>
<summary><b>🍎 macOS 用户首次安装必读（Gatekeeper / 本地网络权限 / mpv 准备）</b></summary>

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
<summary><b>🪟 Windows 运行环境说明（WebView2 Runtime）</b></summary>

AniBox 在 Windows 上依赖 **Microsoft Edge WebView2 Runtime（≥ 109）**，缺失时应用可能无法启动或白屏：
- 安装包已内置联网自动检测与安装兜底（`downloadBootstrapper`）。
- 如遇完全无法启动，可前往微软官方下载并安装 [WebView2 Evergreen Bootstrapper](https://go.microsoft.com/fwlink/p/?LinkId=2124703)（约 1.8 MB）。

</details>

### 2. 登录与配置目录

- **宽容地址输入 & 游客模式**：NAS 地址支持 `192.168.1.10:18888` 等裸 IP 写法（自动补全协议与端口），同时支持 **FN Connect / FNID** 等连接方式；暂不连接 NAS 也可直接进入体验发现页、资源聚合与社区等功能。
- **本机配置落盘**：Windows 位于 `%APPDATA%\com.anibox.app\`（含 `config.json`、`cache/`、`history.json`、`metadata_overrides.json` 等）。
  > ⚠️ `config.json` 在勾选「记住密码」或绑定账号后可能含本机明文凭据，切勿分享或上传该文件。

---

## 🛠️ 技术栈与本地构建

### 核心架构

| 层级 | 技术选型与实现 |
| --- | --- |
| **桌面壳与后端** | **Tauri 2**（Rust 2024 edition） |
| **前端界面** | **React 19 + TypeScript + Vite**，Lucide 图标，分层原生 CSS |
| **视频播放** | 独立 `mpv.exe` + 命名管道 IPC（JSON 行协议），支持一体窗口引擎与热驻留；可选本机 PotPlayer |
| **画质与脚本** | `portable_config` 集成 uosc / modernz、Anime4K 着色器、NVIDIA RTX VSR / HDR、`smart_skip` |
| **本地中转服务** | Go `proxy.exe`（NAS 拉流中转）、弹幕 shim（多源弹幕聚合）、本地续签代理（网盘直链） |
| **自定义协议** | `fntvimg`（NAS / TMDB / Bangumi 图片三级缓存代理）、`fntvweb`（热补丁资源覆盖层） |
| **元数据与同步** | Bangumi、TMDB、AniList GraphQL、Trakt OAuth & Scrobble |

### 本地开发与构建

```bash
# 1. 克隆仓库并安装前端依赖
git clone https://github.com/FNOSP/AniBox.git
cd AniBox
npm install

# 2. 启动开发模式
npm run tauri dev

# 3. 仅构建前端 / 跑 Rust 单元测试
npm run build
cargo test --manifest-path src-tauri/Cargo.toml

# 4. 构建安装包（需本地提前准备 third_party/fntv-mpv 与 third_party/proxy，见下方说明）
npm run tauri build
```

> **资源与密钥说明**：
> - `third_party/` 目录下的 `mpv.exe`、`portable_config`、`proxy.exe` 等二进制组件不入库；发布打包前由 `tools/stage-bundle-resources.mjs` 裁剪并暂存至打包资源目录。
> - 仓库不包含任何明文密钥、token 或镜像准入密钥；相关凭据仅通过运行时环境变量或本地 `secrets/*.local` 在构建期注入。

<details>
<summary><b>📁 仓库目录结构一览</b></summary>

```text
AniBox/
├── src/                           # 前端（React 19 + TypeScript）
│   ├── components/                # 按功能域拆分：home / discover / library / detail / history /
│   │                              # cloud115 / webrs / community / feedback / settings / liquid-theme ...
│   ├── hooks/                     # 手柄、刷新、二维码登录等自定义 Hooks
│   ├── lib/                       # API 封装、焦点导航、自适应取色、主题与缓存工具
│   └── styles/                    # 分层样式表
├── src-tauri/                     # Rust 核心后端
│   ├── src/                       # fnapi / authx / mpv / mpv_integrated / rtx / nas_subtitle /
│   │                              # cloud* / emby / webdav / webrs / bgm / tmdb / trakt* /
│   │                              # danmaku* / duanju / iptv / resource_search / update / community ...
│   └── tauri.conf.json            # Tauri 窗口与打包配置
├── fpk/                           # 飞牛影视网页端增强微应用（AniBox fpk）
├── android/                       # 原生 Android 手机与平板客户端（Kotlin + Jetpack Compose + libmpv）
├── docs/                          # 文档与实机截图（docs/pic/）
├── tools/                         # 构建辅助与 WebView2 检测脚本
├── THIRD_PARTY_NOTICES.md         # 随包第三方组件归属与许可声明
├── PRIVACY.md                     # 隐私与数据流向说明
└── LICENSE                        # GNU AGPL-3.0
```

</details>

---

## 📜 版权、合规与特别感谢

> 本节是发布与二次分发时必须保留的声明。若你修改并分发 AniBox，请同时保留本节、`LICENSE` 与 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)。

### 开源许可证（AGPL-3.0）

- AniBox 基于 **GNU Affero General Public License v3.0（AGPL-3.0）** 开源，完整条款见 [`LICENSE`](LICENSE)。
- 衍生分发或通过网络提供服务时（AGPL-3.0 第 13 条），须以 AGPL-3.0 开放对应源代码，并保留原始版权及 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) 声明。

### 数据源与第三方组件声明

- **TMDB**：**This product uses the TMDB API but is not endorsed or certified by TMDB.** 数据与图片来自 [The Movie Database (TMDB)](https://www.themoviedb.org/)。
- **Trakt**：AniBox uses Trakt but is not endorsed or certified by Trakt. 数据流向与隐私说明见 [`PRIVACY.md`](PRIVACY.md)。
- **Bangumi & AniList**：番组条目、剧集、角色与评论数据来自 [Bangumi 番组计划](https://bgm.tv/)；放送时刻来自 [AniList](https://anilist.co/) 官方 GraphQL API。
- **弹幕数据**：弹幕数据来自 [弹弹play 开放平台（Dandanplay）](https://www.dandanplay.com/)，遵循其开放 API 条款与署名要求；内置 B 站弹幕链路与自建 [danmu_api](https://github.com/huangxd-/danmu_api) 仅作为可选来源。
- **播放内核与 UI**：使用来自 [Yaozhil/mpv-Yaozhi](https://github.com/Yaozhil/mpv-Yaozhi) 的第三方预编译 [mpv](https://github.com/mpv-player/mpv)（非本项目构建，版权归 mpv 项目及构建者所有，遵循 GPL/LGPL）；播放器脚本与界面使用 [uosc](https://github.com/tomasklaen/uosc)、[uosc_danmaku](https://github.com/Tony15246/uosc_danmaku)、[Anime4K](https://github.com/bloc97/Anime4K) 等开源组件；[PotPlayer](https://potplayer.daum.net/) 为第三方专有软件，仅调用用户本机版本、不随包分发。
- **在线资源、IPTV 与短剧合规边界**：在线检索与播放功能仅提供解析与播放能力，内容全部由用户自行接入的第三方规则（如 [Predidit/KazumiRules](https://github.com/Predidit/KazumiRules) 社区格式）或资源站提供，本软件不内置、不运营、不托管任何内容站点；IPTV 直播聚合参考 [akiralereal/iptv](https://github.com/akiralereal/iptv)（GPL-3.0），短剧核心模块遵循 GPL-3.0 许可（详见 [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md)）。
- **商标声明**：「飞牛影视」「fnOS」「飞牛私有云」等名称与商标归其各自权利人所有。AniBox 为独立第三方客户端，与飞牛官方无任何隶属、合作或背书关系。

### 反馈与交流

- **应用内反馈**：侧栏「反馈」入口可直接提交工单与脱敏日志，无需离开客户端。
- **官网与交流**：[https://690075.xyz](https://690075.xyz) &nbsp;｜&nbsp; QQ 交流群：**823166605** &nbsp;｜&nbsp; [爱发电支持](https://ifdian.net/a/anibox)
- **参与贡献**：欢迎提交 Issue 与 Pull Request；提交前请确保 `npm run build` 与 `cargo test --manifest-path src-tauri/Cargo.toml` 通过，切勿提交密钥、本地状态或个人数据。

<p align="center">
  <sub>AniBox · 基于 AGPL-3.0 开源 · 仅供个人学习与自用</sub>
</p>
