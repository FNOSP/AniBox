/* [lc-1902] 网盘扫码登录的统一状态机（登录页与「网盘接入」页共用）。

   背景：两处各写了一份 `setInterval(2000)` + 各自的 qr/qrMsg/stopPoll，问题一致：
     · setInterval 不等待上一次 invoke 返回 → 轮询会叠罗汉（百度 channel/unicast 是 30s
       长轮询，一次请求还在飞，下一拍又发一条，越堆越多，上游直接限流）；
     · 后端回「已过期」只 setErr 停轮询 → 用户看到一张死码，必须自己点刷新；
     · 没有倒计时，不知道码什么时候失效。
   这里改成「一轮结束再等 2s」的串行循环：到点（expiresAtMs，与后端 TTL 同源）自动换码，
   过期/瞬时网络失败都有上限重试，最终停在明确文案上等用户手点。

   [lc-1903] 两处修正：
     · 到点先进 90s 宽限窗继续问上游（确认往往发生在最后几秒），只有上游明确回 expires 才换码，
       避免把「已确认的码」刷掉（表现就是「手机点了确认、桌面没反应」）；
     · 失败按 网络 / 授权 / 限流 三类给文案，不再一律「网络不稳定」。

   状态：loading（取码中）→ waiting（待扫码）→ scanned（已扫待确认）→ success
        / expired（连续换码仍过期）/ error（重试后仍失败） */
import { useCallback, useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";

export type CloudQrPhase = "idle" | "loading" | "waiting" | "scanned" | "success" | "expired" | "error";

type StartResp = {
  qrcode: string;
  state?: string;
  hint?: string;
  uid?: string;
  time?: string;
  sign?: string;
  expiresAtMs?: number;
  /** [lc-2621] 设备码模式的短验证码（百度等），扫码不便时手输 */
  userCode?: string;
  /** 设备码模式的验证页地址 */
  verifyUrl?: string;
};
type PollResp = { status: number; ok: boolean; userName?: string; expired?: boolean };

const POLL_INTERVAL_MS = 2000;
/** [lc-2626] 百度设备码要求轮询间隔 ≥ 上游给的 interval（实测 5 秒）。
    按 2 秒打会被判定为过于频繁，也有被限流的风险。 */
const DEVICE_POLL_INTERVAL_MS = 5000;
const DEFAULT_TTL_MS = 5 * 60 * 1000;
/** [lc-1903] 本地 TTL 到点后的宽限窗（继续问上游，避免把「刚确认」的码刷掉） */
const QR_GRACE_MS = 90 * 1000;
/** 连续自动换码上限：防止上游异常时无限刷码 */
const MAX_AUTO_REFRESH = 3;
/** 单次轮询允许的连续失败次数（网络抖动不打断整个流程） */
const MAX_POLL_FAILURES = 2;

const sleep = (ms: number) => new Promise<void>((r) => window.setTimeout(r, ms));

/** [lc-1903] 失败分类：网络不通 / 授权换取失败 / 上游限流，文案不再一律「网络不稳定」 */
type PollFailKind = "network" | "auth" | "rate";
function classifyPollError(e: unknown): { kind: PollFailKind; detail: string } {
  const detail = String(e).replace(/^Error:\s*/, "").trim();
  const l = detail.toLowerCase();
  const rate = /429|限流|频繁|too many|rate.?limit/.test(l);
  const net = /timed? ?out|timeout|超时|dns|connect|network|网络|econn|请求失败|响应读取失败|上游 http 5\d\d/.test(l);
  if (rate) return { kind: "rate", detail };
  if (net) return { kind: "network", detail };
  return { kind: "auth", detail };
}
function failText(kind: PollFailKind, detail: string): string {
  if (kind === "network") return `查询扫码状态失败（网络）：${detail}`;
  if (kind === "rate") return `上游限流，稍后自动重试：${detail}`;
  return `查询扫码状态失败（授权）：${detail}`;
}

export function useCloudQrLogin(onSuccess: (provider: string) => void | Promise<void>) {
  const [provider, setProvider] = useState("");
  const [image, setImage] = useState("");
  const [message, setMessage] = useState("");
  const [phase, setPhase] = useState<CloudQrPhase>("idle");
  const [secondsLeft, setSecondsLeft] = useState(0);
  /** [lc-2621] 设备码短验证码（百度扫码不便时手输），空串表示该源没有 */
  const [userCode, setUserCode] = useState("");

  /** 代际号：每次 start/stop 自增，旧循环看到号变了立刻退出（不用手动清 timer） */
  const genRef = useRef(0);
  const deadlineRef = useRef(0);
  /** [lc-2230] 宽限窗（按 TTL 缩放；短 TTL 源为 0） */
  const graceMsRef = useRef(QR_GRACE_MS);
  const hintRef = useRef("");
  const autorefreshRef = useRef(0);
  const aliveRef = useRef(true);
  const successRef = useRef(onSuccess);
  successRef.current = onSuccess;

  useEffect(() => {
    aliveRef.current = true;
    return () => {
      aliveRef.current = false;
      genRef.current += 1;
    };
  }, []);

  const stop = useCallback(() => {
    genRef.current += 1;
  }, []);

  const start = useCallback(async (prov: string, auto = false) => {
    if (!aliveRef.current) return;
    const gen = ++genRef.current;
    if (!auto) autorefreshRef.current = 0;
    setProvider(prov);
    setImage("");
    setPhase("loading");
    setMessage("正在获取二维码…");
    setSecondsLeft(0);
    try {
      let resp: StartResp;
      let poll: () => Promise<PollResp>;
      /* [lc-2616] 登录通道按「该家还有没有可用的网页扫码」分流：
         · 阿里 —— 网页扫码 2024 后已废弃（出码正常但换不到凭据），走桌面 OAuth
           （`aliyun_oauth_login`：内嵌 webview + secp256k1 设备签名）。
         · 123 —— 走开放平台浏览器授权（`cloud_oauth_login_123`）。
         · 百度 —— [lc-2621] 改走**开放平台设备码**（`cloud_baidu_device_*`）：
           `device/code` 出码 → 手机百度 App 扫码或到 openapi.baidu.com/device
           输验证码 → 轮询换 token。**不需要回调地址**，比授权码模式少一个
           后台登记项，也不会出现「授权页打不开/窗口干等」。
           实测：出码 200、qrcode_url 是真 PNG、未授权轮询回 authorization_pending。
         · 115 —— 网页扫码通道**仍存活**（实测换 Cookie 端点 HTTP 200），
           失败原因是旧实现不跟 302 重定向拿不到 UID/CID/SEID（后端已修）。
           [lc-2621] 更正：开放平台通道**能播放**（官方 `open/video/play`
           返回 `video_url`），早先「不能取流」的说法是错的；但它仍需自备
           AppID 且要过开发者审核，故默认路径不变（网页扫码优先）。
         · 夸克 / 光鸭 —— 原扫码通道可用。 */
      if (prov === "aliyun" || prov === "123") {
        // 这两家是「开窗授权」而不是「扫码轮询」：整条流程在一次 invoke 里跑完
        setMessage("正在打开授权窗口…");
        setPhase("scanned");
        const fn = prov === "aliyun" ? "aliyun_oauth_login" : "cloud_oauth_login_123";
        try {
          const r = await invoke<{ ok?: boolean; userName?: string }>(fn);
          if (!aliveRef.current || gen !== genRef.current) return;
          setPhase("success");
          setMessage(r?.userName ? `登录成功：${r.userName}` : "登录成功");
          setSecondsLeft(0);
          try {
            await successRef.current(prov);
          } catch {
            /* ignore */
          }
        } catch (e) {
          if (!aliveRef.current || gen !== genRef.current) return;
          const { kind, detail } = classifyPollError(e);
          setPhase("error");
          setMessage(failText(kind, detail));
        }
        return;
      }
      if (prov === "115") {
        const r = await invoke<StartResp>("cloud115_qr_start");
        resp = r;
        poll = () =>
          invoke<PollResp>("cloud115_qr_poll", { uid: r.uid, time: r.time, sign: r.sign });
      } else if (prov === "baidu") {
        // [lc-2621] 百度开放平台设备码：不需要回调地址，轮询语义与其它家一致
        const r = await invoke<StartResp>("cloud_baidu_device_start");
        resp = r;
        poll = () => invoke<PollResp>("cloud_baidu_device_poll", { state: r.state });
      } else {
        const r = await invoke<StartResp>("cloud_qr_start", { provider: prov });
        resp = r;
        poll = () => invoke<PollResp>("cloud_qr_poll", { provider: prov, state: r.state });
      }
      if (!aliveRef.current || gen !== genRef.current) return;

      /* [lc-2626] 轮询节奏按源区分：百度设备码上游明确要求 >= interval（5s），
         其余源沿用 2s。之前统一 2s 对百度属于超频调用。 */
      const pollMs = prov === "baidu" ? DEVICE_POLL_INTERVAL_MS : POLL_INTERVAL_MS;

      // 与后端 QrState 的 TTL 同源；后端没给就退回 5 分钟
      deadlineRef.current = resp.expiresAtMs ?? Date.now() + DEFAULT_TTL_MS;
      // [lc-2230] 宽限窗按 TTL 缩放：光鸭是 OAuth 设备码，上游只给 120s，
      // 再留 90s 宽限就是在一直问一个已作废的 device_code（上游只会回 expired）。
      // 短 TTL 的源（<=3min）不留宽限，到点直接换码。
      const ttlMs = Math.max(0, deadlineRef.current - Date.now());
      graceMsRef.current = ttlMs <= 3 * 60 * 1000 ? 0 : QR_GRACE_MS;
      hintRef.current = prov === "115"
        ? "打开 115 生活 App（或 115 App）扫一扫登录"
        : resp.hint || "打开对应网盘 App 扫一扫登录";
      setImage(resp.qrcode);
      setUserCode(resp.userCode ?? "");
      setPhase("waiting");
      setMessage(hintRef.current);

      // 倒计时（与后端 QrState 的 TTL 同源，只做展示；真正换码由下面循环判定）
      const tick = window.setInterval(() => {
        if (!aliveRef.current || gen !== genRef.current) return;
        setSecondsLeft(Math.max(0, Math.ceil((deadlineRef.current - Date.now()) / 1000)));
      }, 1000);
      const cleanup = () => window.clearInterval(tick);

      let failures = 0;
      // [lc-1903] 本地 TTL 到点后不立刻换码，先留一段「宽限窗」继续问上游：
      //   · 上游各家真实有效期不一（阿里实测 15 分钟），本地 5 分钟只是保守估计；
      //   · 用户常常在最后几秒才点确认，到点就换码会把「已确认的码」直接刷掉 → 「手机点了没反应」；
      //   · 真过期时上游会回 status=3（expired），下面照样立刻换码，不会白等。
      const hardDeadline = deadlineRef.current + graceMsRef.current;
      let graceNoted = false;
      // 串行轮询：上一轮返回后再等 2s，绝不叠请求
      while (aliveRef.current && gen === genRef.current) {
        const now = Date.now();
        if (now > hardDeadline) {
          cleanup();
          if (autorefreshRef.current < MAX_AUTO_REFRESH) {
            autorefreshRef.current += 1;
            setPhase("expired");
            setMessage("二维码已过期，正在刷新…");
            void start(prov, true);
          } else {
            setPhase("expired");
            setMessage("二维码多次过期，请点「刷新二维码」重试");
          }
          return;
        }
        const left = deadlineRef.current - now;
        const wait = left > 0 ? Math.min(pollMs, left) : pollMs;
        // 没有宽限窗的源（短 TTL 设备码）到点直接换码，别报「正在确认」再问一个作废的码
        if (left <= 0 && !graceNoted && graceMsRef.current > 0) {
          graceNoted = true;
          setMessage("二维码已到展示时限，正在确认登录结果…");
        }
        await sleep(wait);
        if (!aliveRef.current || gen !== genRef.current) return;

        try {
          const p = await poll();
          if (!aliveRef.current || gen !== genRef.current) return;
          failures = 0;
          if (p.ok) {
            cleanup();
            setPhase("success");
            setMessage(p.userName ? `登录成功：${p.userName}` : "登录成功");
            setSecondsLeft(0);
            // 登录已经成功：后续刷新列表/登录态失败只影响展示，不能倒灌成「扫码失败」
            try {
              await successRef.current(prov);
            } catch {
              /* ignore */
            }
            return;
          }
          if (p.expired || p.status === 3) {
            cleanup();
            if (autorefreshRef.current < MAX_AUTO_REFRESH) {
              autorefreshRef.current += 1;
              setPhase("expired");
              setMessage("二维码已过期，正在刷新…");
              void start(prov, true);
            } else {
              setPhase("expired");
              setMessage("二维码多次过期，请点「刷新二维码」重试");
            }
            return;
          }
          if (p.status === 1) {
            setPhase("scanned");
            setMessage("已扫码，请在手机上确认登录");
          } else {
            setPhase("waiting");
            setMessage(hintRef.current);
          }
        } catch (e) {
          if (!aliveRef.current || gen !== genRef.current) return;
          failures += 1;
          const { kind, detail } = classifyPollError(e);
          if (failures > MAX_POLL_FAILURES) {
            cleanup();
            setPhase("error");
            setMessage(
              kind === "network"
                ? `${failText(kind, detail)}（检查网络/代理后点「刷新二维码」重试）`
                : kind === "rate"
                  ? `${failText(kind, detail)}（等 1 分钟后点「刷新二维码」）`
                  : `${failText(kind, detail)}（点「刷新二维码」重新扫码）`,
            );
            return;
          }
          setMessage(`${failText(kind, detail)}，重试中…（${failures}/${MAX_POLL_FAILURES}）`);
          await sleep(1000);
        }
      }
      cleanup();
    } catch (e) {
      if (!aliveRef.current || gen !== genRef.current) return;
      setPhase("error");
      setMessage(String(e));
    }
  }, []);

  return {
    provider,
    image,
    message,
    phase,
    secondsLeft,
    /** [lc-2621] 设备码短验证码；空串 = 该源不需要手输 */
    userCode,
    start,
    stop,
    /** 正在取码/轮询中（success/expired/error 即为已停） */
    busy: phase === "loading" || phase === "waiting" || phase === "scanned",
  };
}
