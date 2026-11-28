# AniBox fpk 网页端重做设计（自建 SPA + 网页播放器）

> 状态：设计定稿（弹幕方案已拍板：B站同款引擎复用）
> 日期：2026-11-29
> 关联：本方案替代「反代飞牛原网页 + payload 注入」的现行 fpk 形态

---

## 1. 背景与目标

**现状**：fpk = Go 反代（`fpk/src/go/internal/proxy/`）+ 往飞牛影视中心原网页注入 payload
（`fpk/src/preload/plugins/` 30 个插件、约 2.24 万行，经 `inject/inject.go:25-68` 插 `<script>`）。
上游飞牛一发版注入即碎，无法自测。

Emby 社区的同款方案（Emby-In-One / MediaRelay，代理替换整包）同样脆弱——这条路线已被
Emby 生态验证为死胡同，自建整站是唯一正解。

**目标**：

1. fpk 重做为**独立自建 SPA**（React + Vite），不再注入飞牛原网页；
2. 播放器走**网页播放器**（hls.js 引擎 + 双后端，见 §6）；
3. 桌面端 UI 与逻辑**最大化复用**（§5）；
4. Go 代理层（路由 / authx 签名 / Cookie / WebSocket）**整段保留**，只把
   「反代飞牛 HTML + 注入」换成「托管自建 SPA + 反代 fnOS API / 视频流」。

---

## 2. 现状盘点摘要（重做依赖的关键事实）

### 2.1 fpk 现有架构

| 事实 | 位置 |
|---|---|
| fpk 根目录 / README | `fpk/` |
| payload 构建：esbuild → IIFE user.js | `fpk/scripts/build-userjs.mjs`（alias 把 electron/fs/path 映射到 `fpk/src/shim/`） |
| Go 后端入口（默认 0.0.0.0:22350） | `fpk/src/go/cmd/fntvplus/main.go` |
| 路由表（全部） | `fpk/src/go/internal/proxy/proxy.go:55-141` |
| authx 签名 oracle / 通用签名桥 | `fpk/src/go/internal/bridge/bridge.go`（`genAuthx` :173、`handleFnOS` :225、`handleFnOSAuthx` :285，白名单限 `/v/api/` 前缀） |
| 网页端签名材料提取（现注入版） | `fpk/src/preload/web/signMaterials.ts` |
| Cookie 剥离 / Host 剥端口 / 重定向拉回 | `proxy.go`（`relaxSetCookieForDirect` :433、`stripPort` :473、`directLocation` :407） |
| WebSocket 手工 TCP 隧道 | `proxy.go:504-561` |
| 访问密码门禁 | `proxy.go:134-138`（`internal/security` Gate 包裹整棵路由树） |
| go:embed | `inject/inject.go:25`（user.js）、:28（qrcode.png）、`bridge/bili.go:17`、`bridge/logos.go:14` |
| 打包链 | `fpk/tools/buildfpk/main.go`（重建 payload → 交叉编译 → syncPayload :323-345 → fnpack） |
| 安装向导 | `fpk/wizard/install`（端口：服务 22350 / 影视 5666）、`fpk/cmd/install_callback`、`fpk/cmd/main` |
| IPC→bridge 映射表（新前端 API 层底稿） | `fpk/src/shim/electron.js`（1031 行，通道名 → `/app/fntvplus/api/bridge/*`） |

### 2.2 桌面端前端（`src/`）

- 规模：约 160 个 ts/tsx、4.95 万行；`App.tsx` 2085 行集中全部顶层 state；
- API：**55 个文件全走 Tauri `invoke`，无任何 fetch**；命令清单见 `src-tauri/src/lib.rs:4722` `generate_handler![...]`；
- 状态管理：无状态库、无路由（自研 view state，`App.tsx:78/:81`）；
- UI：原生编号 CSS（`src/styles/01-tokens.css` 起 57 个）+ CSS 变量 token + `lucide-react`；
- 弹幕资产：`fpk/src/preload/plugins/danmakuWeb.ts`（2856 行，**B站同款 canvas 逐帧重绘引擎**，
  样式旋钮 / 来源详情面板 / 切集去重齐备，数据通道走 shim → bridge `danmaku/prepare|candidates|pick`）。

---

## 3. 调研结论（选型依据）

### 3.1 Emby 网页播放器

- Emby 官方 web 前端闭源且混淆，MediaBrowser 组织无源码仓库；
- jellyfin-web 是其 GPL 直系后代（Emby 3.5 fork）——**只学思路不抄代码**（GPL-2.0-only 与本项目 AGPL 不兼容）；
- 可借鉴的协议语义（详见 §6）：PlaybackInfo 式播放前协商、三端点进度上报（10s 自动 + 交互即时）、
  `PlaySessionId` 贯穿、转码 seek = 重开会话、会话活性 = segment 拉流 + ping 双信号、
  切档/切轨 = 显式重建播放、ASS 走前端 WASM 渲染而非烧录。

### 3.2 网页播放器生态（2026）

| 结论 | 依据 |
|---|---|
| 引擎 = hls.js（无第二答案） | 行业默认；Vidstack/Mux Player/Media Chrome/Plyr 已全部并入 Video.js 10，Vidstack 进入维护模式勿选 |
| UI 壳 = ArtPlayer | 活跃、轻量、UI 高度可定制；Video.js 10 为备选（更重生态） |
| Shaka / xgplayer / DPlayer / NPlayer | Shaka 的 DRM/DASH 强项用不上；xgplayer 直播强项点播无优势；DPlayer 停更、官方弹幕服务器已挂；NPlayer 低活跃 |
| ASS 字幕 = JASSUB（libass WASM） | 浏览器原生不支持 ass/ssa/pgssub；字体 NAS 下发；烧录只留兜底开关 |
| libmedia（LGPL-3.0） | WebCodecs 硬解 + wasm 软解，可直解 mkv/HEVC——列为第四态兜底，见 §7 |

### 3.3 弹幕（**已拍板：B站同款引擎**）

- 否决 artplayer-plugin-danmuku：DOM 渲染（每条弹幕一个节点），
  高密度下内存增长到崩溃（ArtPlayer issue #951）、防重叠 + 小显示区顶部堆积（#375），
  且绑死 ArtPlayer 实例（libmedia 模式无 video 元素，无法复用）；
- 否决 weizhenye/Danmaku 主案：canvas 核合格但功能面（样式旋钮体系）需重建；
- 否决 CCL（DOM 老化）、字节 DanmakuRenderEngine（Android 原生、2025-04 已归档）；
- **定案：搬 `fpk/src/preload/plugins/danmakuWeb.ts`（B站同款 canvas 逐帧重绘）拆耦合复用**，
  用户既有弹幕体验零迁移，详见 §8。

---

## 4. 总体架构

```
浏览器
  │  https://NAS:22350/app/fntvplus/web/            ← 自建 SPA（go:embed 静态资源）
  ▼
Go 代理层（fpk/src/go/internal/{proxy,bridge,security,config}，整段保留）
  ├─ /app/fntvplus/web/*        → embed 的 SPA assets（新增）
  ├─ /app/fntvplus/api/bridge/* → 服务桥（trakt/tmdb/bangumi/douban/bili/danmaku/skip/签名 oracle，已有）
  ├─ /app/fntvplus/api/bridge/webapp/* → 新增媒体库命令族转发（§9）
  ├─ /v/*                       → fnOS 影视 API/图片/转码流反代（保留；注入逻辑仅旧路径保留做回退）
  ├─ WebSocket / authx / Cookie / 访问密码门禁（保留）
  ▼
fnOS 影视中心（5666）
```

### 4.1 platform 适配层（复用桌面的关键技巧）

新工程导出与 Tauri 同签名的 `invoke<T>(cmd, args)`，网页端实现为「命令名 → bridge HTTP」路由表，
底稿直接继承 `fpk/src/shim/electron.js` 的映射表。桌面组件拷贝后唯一改动是把
`import { invoke } from "@tauri-apps/api/core"` 换成 `import { invoke } from "@/platform"`，
组件本体 95% 原样。

### 4.2 新工程目录树

```
fpk/webapp/
  package.json          # 独立 Vite React 工程（依赖：hls.js、artplayer、jassub）
  vite.config.ts
  src/
    platform/           # invoke.ts（命令→bridge HTTP 路由）· events.ts（桌面 listen 事件的网页替代）
    api/                # fnapi 高层封装（条目/详情/搜索/进度/收藏/观看状态）
    pages/              # home/ library/ detail/ discover/ tracking/ history/ search/ settings/
                        #（拷贝自桌面 src/components，invoke 换 platform）
    player/             # 播放器（全新，§6）
      PlaybackManager.ts  # 编排：决策/队列/上报（学 jellyfin playbackmanager 语义）
      engine/             # MediaEngine 接口 + HlsEngine + WasmEngine
      quality.ts          # resetQuality 原地换档 / 直链↔转码重开 三分支
      subtitles/          # JASSUB 接入 + 字体下发
      danmaku/            # §8 弹幕层
      progress.ts         # 10s 自动上报 + 暂停/seek/切轨即时上报 + Stopped 显式上报
    components/         # PosterCard / Modal / ScrollRow 等共用件（拷贝自桌面）
    lib/                # 拷贝自桌面 src/lib（见 §5 复用清单）
    styles/             # 拷贝自桌面 57 个编号 CSS
  bridge 侧（Go）：internal/bridge/webapp.go   # 媒体库命令族转发（§9）
```

### 4.3 共存与回退

- 新 SPA 先挂 `/app/fntvplus/web/`，与 `/v/`（旧注入版）**共存**；
- 稳定后 `/v/` 302 过去，注入插件路径保留做应急回退（一个开关）；
- 登录复用 fpk 代理现有机制（Cookie 落 IP + 访问密码门禁），SPA 不做登录页；
  未登录跳现有飞牛登录页，回来 Cookie 已落。

---

## 5. 桌面端复用清单

### 5.1 直接复用（零改动）

`lib/libMatch.ts`（标题匹配，与 Rust 同口径）、`lib/watchStats.ts`（统计/热力图/年度报告）、
`lib/errors.ts` / `upstreamError.ts` / `format.ts` / `region.ts` / `heroMeta.ts` / `images.ts` /
`chrome.ts` / `adaptiveTone.ts` / `motion.ts` / `uiOpacity.ts` / `theme.ts` / `focusNav.ts`、
`lib/liquid/*`（液态主题纯逻辑）、`lib/feedbackUnread.ts`、57 个编号 CSS token 体系、lucide 图标。

### 5.2 重接线即可用（invoke → platform）

全部页面组件：home、library、detail（含 polaris/ 11 文件）、discover（Bgm/Duanju/Iptv/Source/Polaris/
tracking 追剧日历）、search、history、person、settings、common（PosterCard 等）。
hooks 层 7/8 个需换事件源。

### 5.3 小改

`lib/settings.ts`（存取换 HTTP）、`lib/watched.ts`、`lib/detailArtwork.ts`、
`lib/api.ts` / `lib/community.ts`（数据层重写为 bridge HTTP，接口形状保留）。

### 5.4 裁剪项（不进网页端第一版）

TitleBar / NavCapsule（桌面壳）、mpv 面板/着色器/插帧（浏览器无对应物）、更新器/安装器、
**社区 v2（数据后端在桌面 Rust 进程内，需接远程服务或缓做）**、JavHub / 115 / 云盘播放（后端在桌面 Rust）、
液态主题（移动端性能待验证，后置）。

---

## 6. 播放器设计

### 6.1 分层

```
播放页 React UI（清晰度菜单 / 弹幕开关 / skip / 下一集 / 播放方式徽标）← 引擎无关
  ├─ MediaEngine 接口（open / seek / setRate / selectTrack / destroy / onTimeUpdate / 事件）
  ├─ HlsEngine：video 元素 + hls.js + ArtPlayer 壳        ← 主路线
  └─ WasmEngine：libmedia AVPlayer + 简版自研控件条       ← 兜底车道（§7）
```

### 6.2 播放方式决策（四态徽标）

```
拿到飞牛 mediainfo（容器 + codec + 音轨 + 字幕全量，阶段 1 bridge 就按全量留字段）
  ├─ mp4 + H.264/AAC                        → ① 原生直连（video.src，本地 seek）
  ├─ 转码需求（浏览器解不动 / 移动端 / 烧录字幕）
  │                                          → ② 飞牛转码 m3u8（hls.js）
  ├─ 直链但容器/编码特殊（mkv、HEVC 无硬解、内嵌多音轨/ASS）且用户开「原盘直连」
  │    ├─ WebCodecs 硬解可用                → ③ 直连硬解（libmedia WebCodecs）
  │    ├─ 不支持硬解 + ≤1080p              → ④ 直连软解（libmedia wasm，simd→atomic→baseline）
  │    └─ 4K / iOS / 失败                   → 回退 ②
  └─ 直播 IPTV                              → hls.js
```

### 6.3 会话协议（学 Emby 语义，映射到飞牛现有接口）

| Emby 语义 | 我们的实现 |
|---|---|
| PlaybackInfo 协商 | 飞牛 `video/play` 返回 FileStream/VideoStream + 客户端能力探测（`MediaSource.isTypeSupported`），决策留实现层，出徽标 + 转码原因 |
| 三端点上报 | 10s 自动 + 暂停/恢复/seek/切轨即时补发；`PlaySessionId` 对应飞牛会话；**停止必须显式上报**（否则转码进程等空闲超时才被杀） |
| 转码 seek | 一律带新位置重开会话 + 分片 410 退避重试（飞牛转码流不支持流内 seek，已验证）；**不做流内 seek** |
| 切档 | 转码中换档走 `media.resetQuality` **原地换档**（同一 m3u8 不 reload，飞牛比 Emby 强）；直链↔转码才重开。三分支照桌面端已逆向结论（lc-2305~2311）：`play/play` 的 media_guid 用 `FileStream.guid`、video/audio_guid 传真实值、`video_encoder` 按源编码选 hevc/h264、请求前后打点 + 12s 超时 |
| 会话活性 | segment 拉流本身保活；预读 15s；转码 playlist 分片少（3–5 段）注意缓冲参数 |

### 6.4 字幕

内嵌/外挂 ASS·SSA → JASSUB WASM 渲染，字体文件 NAS 端下发；
转码烧录字幕仅作兜底开关（省转码 CPU 的同时保真度最高）。

---

## 7. 路线 B：libmedia 直连软解（兜底车道，阶段 3B）

- **默认路径仍是「解不动就转码」**；libmedia 只在设置项「原盘直连（软解）」开启时进入
  （三态：智能 / 强制开 / 关，默认智能；每片记忆）；
- wasm 分发：只带 `dist/decode`（按 codec 单文件按需加载，simd→atomic→baseline 探测链），
  **encode 侧 x264/x265 wasm 是 GPL 传染源，严禁进包**（打包校验清单加一条：产物中不存在 dist/encode）；
- 托管：R2 桶懒拉 + fpk 本地缓存（沿用 AI 组件分发惯例），控制安装包体积；
- 多线程前提 SharedArrayBuffer → Go 代理对 SPA 响应加
  `Cross-Origin-Opener-Policy: same-origin` + `COEP: credentialless`；
  跨域海报需 CORP 头或代理同源化（现状图片已走代理）；无 COOP/COEP 环境回退单线程；
- libmedia 模式收益：seek = 本地 seek（不重开会话）、内嵌音轨/内嵌 ASS 直接可切、零转码 CPU；
- 该模式控件条第一版为简版（播放/暂停/进度/音量/倍速/音轨/字幕），观感与 ArtPlayer 有差异（如实标注），二期统一；
- 风险如实记录：libmedia 单维护者（396 stars）、作者自述早期未用于生产 → 定位实验性兜底，坏了回退转码，主链路不受影响；
- License：LGPL-3.0-or-later，与本项目 AGPL npm 引用兼容，前提不触碰 encode 侧；
- iOS 一律不启用路线 B（自动走转码/原生）。

---

## 8. 弹幕方案（定案：B站同款引擎复用）

### 8.1 三层架构（引擎无关）

```
DanmakuService（业务层，自写 ~300 行）
  ├─ 数据：bridge 三源通道（自建 danmu_api → B站 → 弹弹play）不变
  ├─ 分段喂：按 60s 窗口切弹幕，只把当前窗口交给渲染核（控内存）
  └─ 业务：屏蔽词（继承 fpk 网页端编辑语义）、类型过滤、合并重复、
          时间轴校正（bridge 偏移存储已有）、seek 后重置、密度上限

DanmakuEngine（渲染核：danmakuWeb 拆出，B站同款 canvas 逐帧重绘）
DanmakuLayer（React 组件：canvas 叠播放区上层、控件条下层）
  ├─ HlsEngine → onTimeUpdate 驱动
  └─ WasmEngine → 同一接口驱动，弹幕照常（两模式体验 100% 一致）
```

### 8.2 danmakuWeb 拆耦合清单（`fpk/src/preload/plugins/danmakuWeb.ts`，2856 行）

| 拆除 | 保留 |
|---|---|
| 飞牛页面 DOM 探测（`.xgplayer` 等选择器、页面挂载逻辑） | canvas 逐帧重绘渲染核（滚动/顶部/底部、防碰撞、DPR 适配） |
| electron shim 数据通道（换 DanmakuService 直调 bridge HTTP） | 样式旋钮体系（字号/速度/透明度/显示区域/类型开关） |
| 面板 DOM 结构（换 React 设置面板，设置项定义原样保留） | 切集去重、来源详情面板逻辑、B站同款防碰撞 |

拆出后预计渲染核 + 面板逻辑约 1500–1800 行，落在 `fpk/webapp/src/player/danmaku/`。

### 8.3 二期可选：遮脸防遮挡（B站 danmuku-mask 语义）

video 模式 `drawImage` 采样（转码流经代理同源可读；直链跨域需 `crossOrigin="anonymous"` + CDN CORS 头）；
libmedia 模式帧在 canvas 上直接读。估 +2 天。

### 8.4 验收标准

两引擎模式弹幕行为一致；1.5 万条/集分段喂下 60fps；seek 无鬼影；屏蔽词即时生效；样式设置持久化。

---

## 9. Go bridge 增量清单（`internal/bridge/webapp.go`）

| 命令族 | 说明 |
|---|---|
| `get_items / get_items_global / get_item_detail / refresh_item` | fnOS mediadb/list 族转发 + 签名（复用 `handleFnOS` oracle，扩白名单） |
| `search_items` | 全局搜索转发 |
| 进度上报 / 播放会话（video/play、play/play、media.resetQuality、停止） | 透传 + 请求体校验打点（照桌面端逆向结论） |
| `favorite_* / watched_* / set_item_watched` | fnOS 收藏/观看状态转发 |
| mediainfo 全量字段 | 容器/codec/音轨列表/字幕列表（路线 B 决策依赖，**阶段 1 就要留全**） |
| `bgm_* / trakt / tmdb / bangumi / douban / danmaku / skip / bili` | bridge 通道已有，零新增 |
| 社区 v2 | 缓做（待拍板：接 stats-server 或 Go 重建） |

---

## 10. 分阶段实施计划

| 阶段 | 内容 | 估时 | 验收标准 |
|---|---|---|---|
| 0 | fpk/webapp 脚手架 + platform 层（invoke HTTP 适配 + 命令路由表骨架） | 数天 | 桌面组件在网页端原样渲染 mock 数据 |
| 1 | Go bridge 媒体库命令族（§9）+ mediainfo 全量字段 | 数天 | 真实 NAS 数据走通列表/详情/搜索 |
| 2 | 核心页面拷贝复用（首页/媒体库/详情/搜索）；App.tsx 2085 行集中 state 按页面域重组 | ~1 周 | 页面级验收：详情页/媒体库完整可用 |
| 3 | 播放器主路线（HlsEngine + ArtPlayer + 四态决策 + 上报协议 + resetQuality 三分支 + seek 重开 + JASSUB + skip + 播放记忆） | 1–2 周 | 直连/转码可播、换档原地生效、seek 正常、进度双向同步 |
| 3C | 弹幕层（§8，与 3B 无依赖可并行） | 2–3 天 | §8.4 验收 |
| 3B | libmedia 兜底（§7，主路线交付后启动） | 3–5 天 + 真机调优 | mkv+HEVC 1080p 直链可播、本地 seek 流畅、音轨可切、失败自动回退、产物无 encode wasm |
| 4 | 发现页 / 追剧日历 / 观影记录 / 设置（bridge tmdb/bangumi/douban/trakt 已备） | ~1 周 | 页面级验收 |
| 5 | fpk 集成：go:embed SPA 入口、`/app/fntvplus/web/` 挂载、与 `/v/` 共存开关、buildfpk/build-userjs 构建链改造 | 数天 | 安装包全量校验（密钥注入、SPA 资源、回退路径） |

总计约月级工程，每阶段独立验收交付；真机验证一律走 dev 构建（用户惯例）。

---

## 11. 风险清单

1. 桌面组件宽屏假设 → 手机/平板响应式补课，第一版只保宽屏 + 平板；
2. 液态主题移动端性能待验证（后置）；
3. COOP/COEP 动代理响应头 → 回归验证飞牛图片/转码流代理不受影响；
4. ArtPlayer 对转码 HLS 的时长/缓冲参数（飞牛 playlist 仅 3–5 段）→ 实测调 buffer；
5. 社区 v2 网页端路径未定（数据后端在桌面 Rust 进程内）；
6. libmedia 单维护者项目成熟度（已定位为实验性兜底，不进默认路径）；
7. 弹幕渲染核拆耦合工作量按 8.2 清单控制，超预期就退回「weizhenye/Danmaku 渲染核」备选。

---

## 12. 剩余待拍板

1. 社区 v2：缓做 or 接 stats-server；
2. 阶段 3B（libmedia）是否进首发版本，还是首发后独立小版本；
3. 遮脸防遮挡是否提前到一期。
