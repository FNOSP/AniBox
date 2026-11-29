# AniBox fpk 网页端（自建 SPA）

> 设计文档：`docs/fpk-webapp-redesign.md`（替代「反代飞牛原网页 + payload 注入」形态）

React + Vite 独立工程，构建产物由 Go 后端 `go:embed` 托管在 `/app/fntvplus/web/`，
与 `/v/`（旧注入版）共存（应急回退路径保留）。

## 目录

```
webapp/
  package.json           # 依赖：react/hls.js/artplayer/jassub/lucide-react
  vite.config.ts         # base=/app/fntvplus/web/；dev proxy → FPK_DEV_TARGET
  src/
    platform/            # Tauri invoke 的网页端实现（命令→bridge HTTP 路由）
      index.ts           #   invoke(cmd, ...args)：webapp 命令族 + bridge 通道 + 设置 + 本地态
      events.ts          #   listen/emit：进程内 EventBus（桌面事件源的网页替代）
      window.ts          #   getCurrentWindow shim（无窗口管理器）
      authx.ts           #   签名 oracle 调用（材料不出服务端）
      http.ts / skip.ts  #   fetch 薄壳 / 跳过片头通道（照 shim 同名分支）
    api/                 # 数据层（detailData：详情/季/集/播放会话/进度上报）
    pages/               # 页面容器（页面域 state；壳不再集中全部 state）
      home/ library/ search/ settings/
    player/              # 播放器（§6 设计的完整实现）
      PlaybackManager.ts #   编排：play/info → qualities → 四态决策 → 会话/上报
      engine/            #   MediaEngine 接口 + HlsEngine（hls.js）+ WasmEngine（路线 B 骨架）
      quality.ts         #   resetQuality 三分支（lc-2305~2311 逆向结论）
      progress.ts        #   10s 自动 + 事件即时 + 停止显式（三端点协议）
      subtitles/         #   JASSUB（libass WASM）外挂字幕
      danmaku/           #   §8 弹幕三层：DanmakuEngine（B站同款 canvas 渲染核，danmakuWeb 拆出）
                         #   + DanmakuService（三源/分段喂/屏蔽词/时间轴校正）+ DanmakuLayer
    components/          # 拷贝自桌面 src/components（invoke 已改 @/platform）
    lib/                 # 拷贝自桌面 src/lib（纯逻辑）+ watchHistoryLocal（本机台账 localStorage 版）
    styles/              # 拷贝桌面 57 个编号 CSS + 60-player.css（播放器/壳）
```

## 命令

```bash
npm run dev        # vite dev（proxy → 真机 fpk，FPK_DEV_TARGET 可覆盖）
npm run build      # tsc --noEmit + vite build（产物 dist/）
npm run check      # 仅类型检查
```

打包链（`fpk/tools/buildfpk` 的 `syncWebapp`）：npm build → 拷 dist 到
`src/go/internal/webapp/dist`（embed 入库）→ **校验产物无 dist/encode**（§7 GPL 红线）。

## 已知边界（如实标注）

- 控件条为自研精简版；ArtPlayer 壳替换是二期（依赖已在 package.json）。
- WasmEngine（libmedia 直连软解）为实验性兜底骨架：探测链/接口就绪，
  实际装载待 `dist/decode` wasm 资产就位（R2 懒拉），失败自动回退转码，主链路不受影响。
- JASSUB 字体的 NAS 目录自动发现待 fpk 后端字体枚举端点（当前内置默认字体兜底）。
- 社区 v2 / 云盘 / JavHub / 在线资源（webrs）为裁剪项（§5.4），stub 保留编译面。
- 桌面拷贝组件中未接线的（MetaEditModal / SubtitlePickerModal / SettingsPanel 桌面版等）
  随源入库、类型通过，页面接线在后续阶段补。
