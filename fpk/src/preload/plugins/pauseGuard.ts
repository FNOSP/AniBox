// preload/plugins/pauseGuard.ts
//
// [pause-guard] 影视网页播放器「暂停后自动恢复播放」守卫（网页端）。
//
// 现象（2026-11-28 用户报障）：网页版 fpk 转码播放中暂停，过一会儿视频自己恢复播放。
//
// 根因（真机 bundle 静态取证，assets/bf29a647-…-C0GXBLBd.js 播放页组件）：
//   影视前端对转码流有一个 3s 轮询 hook（iy）：每 3s 调 En(mediaGuid) 拉最新 streamData，
//   当某次返回的数据判定为「转码已完成」（!Sr(data)）时触发 onStreamDataChange 回调，
//   该回调更新 state 后无条件 k?.play() —— 没有任何 paused/手势检查。暂停期间服务端转码
//   继续跑，转完那一刻轮询命中上述分支，暂停中的视频即被拉起。「一会儿」≈ 转码剩余完成时间。
//   对照：直链模式的直链刷新 hook（ey）每一步都有 e.paused 检查，不受影响 —— 只有转码档位中招。
//
// 修复策略（不改影视 bundle，注入层 hook HTMLMediaElement.prototype.play）：
//   同时满足以下全部条件才判为「自动恢复」并拉回暂停：
//     ① 当前处于影视播放页（存在 .trim-mc__video-player--root 容器）
//     ② 用户主动暂停后未恢复（pause 事件发生在用户手势窗口内）
//     ③ 本次 play 调用距最近一次 trusted 用户输入超过手势窗口（= 不在点击/按键调用链上）
//     ④ video 元素与 src 均未变化（同一播放会话；换集/换清晰度/换音轨/MSE 降级必然变其一）
//   处理方式：放行 play()，80ms 后 pause() 拉回 —— 让 xgplayer 的事件驱动状态机走完
//   play→pause 闭环（内部状态与 UI 最终一致），用户侧仅一帧 loading 闪烁，无感知。
//
// 放行路径核对（全部不拦）：
//   · 用户点暂停后点播放按钮 / 按空格恢复：条件③不满足（在手势窗口内）
//   · 连播下一集 / 用户点选集：video 元素按 guid 重建或 src 变 → 条件④不满足
//   · 切清晰度（switchURL/resetQuality）：play_link 变 → 条件④不满足
//   · 片头/片尾跳过（播放中 seek+play）：userPaused=false（未在暂停态）
//   · 网络错误重试 / MSE 降级：多发生在播放态或换 src → 条件②/④不满足
//
// 设计约束：模块级 IIFE + try-catch 全包裹；不动飞牛原生样式；纯浏览器标准 API。

import { registerHook, HookType } from '../core/hooks';
import logger from '../core/logger';

const log = logger;

// ─── 常量 ───

const GESTURE_WINDOW_MS = 1200;    // play 调用距最近用户输入超过该值 = 非手势链
const PAUSE_MARK_WINDOW_MS = 1000; // pause 事件距最近用户输入小于该值 = 用户主动暂停
const RECLAIM_DELAY_MS = 80;       // 自动 play 放行后拉回暂停的延迟
const ATTACH_POLL_MS = 1000;       // video 元素挂载轮询（换集可能重建 video）
const PLAYER_ROOT_SEL = '.trim-mc__video-player--root'; // 影视播放页容器特征

// ─── 全局状态 ───

let lastUserInputAt = 0;
let userPaused = false;
let pausedEl: HTMLVideoElement | null = null;
let pausedSrc = '';
let installed = false;

// ─── 工具 ───

function sessionSrc(v: HTMLMediaElement): string {
    try { return String(v.currentSrc || v.src || ''); } catch { return ''; }
}

function inPlayerPage(): boolean {
    try { return !!document.querySelector(PLAYER_ROOT_SEL); } catch { return false; }
}

// ─── play 拦截判定 ───

function onPlayInvocation(v: HTMLMediaElement): void {
    try {
        if (!userPaused) return;
        if (!inPlayerPage()) return;
        if (Date.now() - lastUserInputAt <= GESTURE_WINDOW_MS) return; // 手势链内（用户点播放/空格）
        if (v !== pausedEl) return;                                    // 元素重建（换集等）→ 放行
        const src = sessionSrc(v);
        if (!src || src !== pausedSrc) return;                         // 换集/换清晰度/换音轨 → 放行
        log.info('[pause-guard] 拦截暂停态下的自动 play（转码完成轮询触发），拉回暂停');
        window.setTimeout(() => {
            try { if (!v.paused) v.pause(); } catch { /* ignore */ }
        }, RECLAIM_DELAY_MS);
    } catch { /* ignore */ }
}

// ─── video 元素事件接线 ───

function attach(v: HTMLVideoElement): void {
    if (v.dataset.fntvPauseGuard === '1') return;
    v.dataset.fntvPauseGuard = '1';

    v.addEventListener('pause', () => {
        // 手势窗口内的 pause = 用户主动暂停（点暂停按钮/空格键；切清晰度等程序 pause
        // 若恰好落在点击链内被误标，后续新会话 play 会经 ④/src 或 playing 事件解除）
        try {
            if (Date.now() - lastUserInputAt <= PAUSE_MARK_WINDOW_MS) {
                userPaused = true;
                pausedEl = v;
                pausedSrc = sessionSrc(v);
            }
        } catch { /* ignore */ }
    });

    v.addEventListener('play', () => {
        try {
            if (Date.now() - lastUserInputAt <= GESTURE_WINDOW_MS) { userPaused = false; return; }
            const src = sessionSrc(v);
            if (v !== pausedEl || src !== pausedSrc) { userPaused = false; return; }
            // 自动 play（马上会被 hook 拉回暂停）：保持 userPaused=true
        } catch { /* ignore */ }
    });

    v.addEventListener('playing', () => {
        // 真正播起来 → 解除暂停态（兜底，防 play 事件被中间件吞掉后状态卡死）
        try {
            if (Date.now() - lastUserInputAt <= GESTURE_WINDOW_MS) userPaused = false;
        } catch { /* ignore */ }
    });
}

// ─── 安装 ───

function install(): void {
    if (installed) return;
    installed = true;

    // 1) 记录最近用户输入（trusted only；capture 尽早收到）
    const mark = (e: Event): void => { if (e.isTrusted) lastUserInputAt = Date.now(); };
    document.addEventListener('pointerdown', mark, true);
    document.addEventListener('keydown', mark, true);
    document.addEventListener('click', mark, true);

    // 2) hook prototype.play
    const origPlay = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function (this: HTMLMediaElement): Promise<void> {
        const p = origPlay.apply(this);
        onPlayInvocation(this);
        return p;
    } as typeof HTMLMediaElement.prototype.play;

    // 3) 轮询接线 video 元素（SPA 换集可能替换 video）
    window.setInterval(() => {
        try {
            const v = document.querySelector('video') as HTMLVideoElement | null;
            if (v) attach(v);
        } catch { /* ignore */ }
    }, ATTACH_POLL_MS);

    log.info('[pause-guard] 已挂载（暂停后拦截转码完成轮询触发的自动 play）');
}

registerHook(HookType.OnReady, () => {
    try { install(); } catch (e) {
        log.error('[pause-guard] 安装失败:', String(e).substring(0, 120));
    }
});
