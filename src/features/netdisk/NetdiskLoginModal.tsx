/** [lc-2588] 网盘账号登录弹窗。
 *
 *  形态对照：boxplayer `features/files/electron/UserLogin.vue`
 *    · 左侧一列 provider（图标 + 名称），点谁切谁
 *    · 右侧内容区按 provider 类型分支：扫码 / 网页授权 / 账号密码
 *    · 扫码是「begin → 每 2s poll → 拿到 account」的循环（`nativeLogin.ts:34-44`）
 *
 *  我们的差异（为什么不是纯照抄）：
 *    · 我们的扫码状态机已经很完善（`hooks/useCloudQrLogin.ts`：串行轮询、TTL 宽限窗、
 *      自动换码、失败三分类），照抄一套新的等于把踩过的坑重踩一遍 —— 直接复用；
 *    · 我们支持的 provider 由后端 `cloud::PROVIDERS` 决定（115/夸克/百度/阿里/123/光鸭）
 *      外加 WebDAV / Emby / Jellyfin，不是那张 18 家的表 —— 只列**真能连的**，
 *      这与用户核心诉求「入口很多但都用不了」直接相关：不摆空入口。
 */
import "../../styles/10-login.css";
import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { useCloudQrLogin } from "../../hooks/useCloudQrLogin";
import {
  addWebdavAccount,
  listMediaServerAccounts,
  logout,
  type MediaServerAccount,
  type ProviderInfo,
  type WebdavAccount,
} from "./api";
import { listWebdavAccounts } from "./api";

/** 一家可登录的 provider。`qr` = 扫码，`form` = 账号表单，`oauth` = 网页授权（暂不做）。 */
type LoginKind = "qr" | "webdav" | "mediaserver";

type LoginTarget = {
  id: string;
  label: string;
  kind: LoginKind;
  /** 已登录时显示的用户名 */
  userName?: string;
  logged?: boolean;
  /** mediaserver 的子类型 */
  msKind?: "emby" | "jellyfin";
};

export function NetdiskLoginModal({
  providers,
  onClose,
  onChanged,
}: {
  providers: ProviderInfo[];
  onClose: () => void;
  /** 登录/添加成功或退出登录后触发（父级重新拉账号列表） */
  onChanged: () => void;
}) {
  const [targets, setTargets] = useState<LoginTarget[]>([]);
  const [active, setActive] = useState<string>("");
  const [err, setErr] = useState("");

  // 组装可登录列表：网盘（扫码）+ WebDAV + 两家媒体服务器
  useEffect(() => {
    const cloud: LoginTarget[] = providers.map((p) => ({
      id: p.id,
      label: p.label,
      kind: "qr" as const,
      userName: p.userName,
      logged: p.logged,
    }));
    const extra: LoginTarget[] = [
      { id: "webdav", label: "WebDAV", kind: "webdav" },
      { id: "emby", label: "Emby", kind: "mediaserver", msKind: "emby" },
      { id: "jellyfin", label: "Jellyfin", kind: "mediaserver", msKind: "jellyfin" },
    ];
    const all = [...cloud, ...extra];
    setTargets(all);
    setActive((cur) => cur || all[0]?.id || "");
  }, [providers]);

  const cur = targets.find((t) => t.id === active);

  return (
    <div className="nd-modal-mask" onClick={onClose}>
      <div className="nd-modal" onClick={(e) => e.stopPropagation()}>
        <header className="nd-modal-head">
          <h3>网盘账号</h3>
          <button className="nd-modal-x" onClick={onClose} title="关闭">
            ×
          </button>
        </header>
        <div className="nd-login">
          <aside className="nd-login-providers">
            {targets.map((t) => (
              <button
                key={t.id}
                className={`nd-login-provider${t.id === active ? " on" : ""}`}
                onClick={() => {
                  setActive(t.id);
                  setErr("");
                }}
                title={t.label}
              >
                <span className="nd-login-provider-name">{t.label}</span>
                <span className={`nd-dot${t.logged ? " ok" : ""}`} />
              </button>
            ))}
          </aside>
          <section className="nd-login-body">
            {err && <p className="nd-err">{err}</p>}
            {cur?.kind === "qr" && (
              <QrLoginPane
                provider={cur.id}
                label={cur.label}
                logged={!!cur.logged}
                userName={cur.userName}
                onDone={() => {
                  onChanged();
                }}
                onLogout={async () => {
                  await logout(cur.id);
                  onChanged();
                }}
                onError={setErr}
              />
            )}
            {cur?.kind === "webdav" && <WebdavPane onDone={onChanged} onError={setErr} />}
            {cur?.kind === "mediaserver" && (
              <MediaServerPane kind={cur.msKind ?? "emby"} onDone={onChanged} onError={setErr} />
            )}
          </section>
        </div>
      </div>
    </div>
  );
}

/** 扫码登录面板。复用既有 `useCloudQrLogin`，只做展示。 */
function QrLoginPane({
  provider,
  label,
  logged,
  userName,
  onDone,
  onLogout,
  onError,
}: {
  provider: string;
  label: string;
  logged: boolean;
  userName?: string;
  onDone: () => void;
  onLogout: () => void | Promise<void>;
  onError: (s: string) => void;
}) {
  const login = useCloudQrLogin(() => {
    onDone();
  });
  const [started, setStarted] = useState(false);
  /* [lc-2618] Cookie 兜底登录：百度/夸克的开放平台授权需要自建应用，
     用户没配 BAIDU_APP_ID 时授权必然失败。后端 `cloud_login_cookie` 支持这两家
     （会先打 uinfo/user 接口验一次 Cookie 真伪再落盘），这里把它做成显式入口，
     而不是让用户卡在「需要开放平台应用凭据」这种对普通用户无解的提示上。 */
  const cookieOk = provider === "baidu" || provider === "quark";
  const [cookieOpen, setCookieOpen] = useState(false);
  const [cookieText, setCookieText] = useState("");
  const [cookieBusy, setCookieBusy] = useState(false);
  const [cookieErr, setCookieErr] = useState("");
  /* [lc-2616] 阿里 / 123 已改走「浏览器授权」（弹一个登录窗口），不是扫码 ——
     按钮与说明文案要跟着变，否则用户会一直等一个不会出现的二维码。
     [lc-2621] 百度改走开放平台**设备码**：会出二维码 + 一串短验证码，
     所以它重新回到「扫码」文案，但提示要说明还能手输验证码。 */
  const webAuth = provider === "aliyun" || provider === "123";
  const startWord = webAuth ? "开始授权" : "开始扫码";
  const redoWord = webAuth ? "重新授权" : "重新扫码";
  const desc = webAuth
    ? "会打开一个登录窗口，在窗口里完成授权即可（凭据只保存在本机）"
    : provider === "baidu"
      ? "用手机百度 App 扫码，或把下方验证码填到 openapi.baidu.com/device"
      : "用手机 App 扫码登录，凭据只保存在本机";

  const submitCookie = async () => {
    if (cookieBusy || !cookieText.trim()) return;
    setCookieBusy(true);
    setCookieErr("");
    try {
      const r = await invoke<{ ok: boolean; userName: string }>("cloud_login_cookie", {
        provider,
        cookies: cookieText,
      });
      setCookieText("");
      setCookieOpen(false);
      void r;
      onDone();
    } catch (e) {
      setCookieErr(String(e));
    } finally {
      setCookieBusy(false);
    }
  };

  // 切到别的 provider 时把上一次的扫码状态清掉，避免残留二维码
  useEffect(() => {
    setStarted(false);
    login.stop();
    // login 里的方法都是稳定的 useCallback，这里只依赖 provider
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [provider]);

  useEffect(() => {
    if (login.phase === "error" && login.message) onError(login.message);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [login.phase, login.message]);

  if (logged) {
    return (
      <div className="nd-pane">
        <p className="nd-pane-title">{label}</p>
        <p className="nd-dim">{userName ? `已登录：${userName}` : "已登录"}</p>
        <div className="nd-pane-actions">
          <button className="nd-btn" onClick={async () => { await onLogout(); setStarted(false); }}>
            退出登录
          </button>
          <button
            className="nd-btn nd-btn-primary"
            onClick={() => {
              setStarted(true);
              void login.start(provider);
            }}
          >
            {redoWord}
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="nd-pane">
      <p className="nd-pane-title">{label}</p>
      {!started && (
        <>
          <p className="nd-dim">{desc}</p>
          <div className="nd-pane-actions">
            <button
              className="nd-btn nd-btn-primary"
              onClick={() => {
                setStarted(true);
                void login.start(provider);
              }}
            >
              {startWord}
            </button>
            {cookieOk && (
              <button className="nd-btn" onClick={() => setCookieOpen((v) => !v)}>
                {cookieOpen ? "取消" : "改用 Cookie 登录"}
              </button>
            )}
          </div>
          {cookieOpen && (
            <div className="nd-form">
              <p className="nd-dim">
                打开 {provider === "baidu" ? "pan.baidu.com" : "pan.quark.cn"} 登录后，
                按 F12 打开开发者工具 → Network → 任选一个请求 → 复制请求头里完整的 Cookie 值
              </p>
              <textarea
                className="set-input"
                style={{ minHeight: 76, resize: "vertical", fontFamily: "monospace", fontSize: 12 }}
                placeholder={
                  provider === "baidu"
                    ? "BDUSS=xxxx; STOKEN=yyyy; ..."
                    : "__pus=xxxx; __puus=yyyy; ..."
                }
                value={cookieText}
                onChange={(e) => setCookieText(e.target.value)}
              />
              {cookieErr && <p className="nd-err">{cookieErr}</p>}
              <button
                className="nd-btn nd-btn-primary"
                disabled={cookieBusy || !cookieText.trim()}
                onClick={() => void submitCookie()}
              >
                {cookieBusy ? "校验中…" : "登录"}
              </button>
            </div>
          )}
        </>
      )}
      {started && (
        <>
          <div className="nd-qr-box">
            {!webAuth && login.phase === "loading" && <span className="nd-dim">二维码获取中…</span>}
            {login.image && (
              <img
                src={login.image}
                alt="登录二维码"
                className="nd-qr"
                onClick={() => void login.start(provider)}
                title="点击刷新二维码"
              />
            )}
          </div>
          <p className="nd-dim">
            {login.message || "请扫码登录"}
            {login.secondsLeft > 0 ? ` · ${login.secondsLeft}s` : ""}
          </p>
          {/* [lc-2621] 百度设备码：扫码不便时把这串短码手输到 openapi.baidu.com/device */}
          {login.userCode && (
            <p className="nd-user-code">
              验证码 <b>{login.userCode}</b>
            </p>
          )}
          <div className="nd-pane-actions">
            <button className="nd-btn" onClick={() => void login.start(provider)}>
              {webAuth ? "重新打开授权窗口" : "刷新二维码"}
            </button>
          </div>
        </>
      )}
    </div>
  );
}

/** WebDAV：列出已有账号 + 新增表单。 */
function WebdavPane({ onDone, onError }: { onDone: () => void; onError: (s: string) => void }) {
  const [accounts, setAccounts] = useState<WebdavAccount[]>([]);
  const [form, setForm] = useState({ name: "", url: "", username: "", password: "" });
  const [busy, setBusy] = useState(false);

  const load = () =>
    listWebdavAccounts()
      .then(setAccounts)
      .catch(() => setAccounts([]));

  useEffect(() => {
    void load();
  }, []);

  const submit = async () => {
    if (busy) return;
    if (!form.name.trim() || !form.url.trim()) {
      onError("名称与地址必填");
      return;
    }
    setBusy(true);
    try {
      await addWebdavAccount(form);
      setForm({ name: "", url: "", username: "", password: "" });
      await load();
      onDone();
    } catch (e) {
      onError(String(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="nd-pane">
      <p className="nd-pane-title">WebDAV 账号</p>
      {accounts.length > 0 && (
        <ul className="nd-account-list">
          {accounts.map((a) => (
            <li key={a.id}>
              <span className="nd-account-name">{a.name}</span>
              <span className="nd-account-url">{a.url}</span>
            </li>
          ))}
        </ul>
      )}
      <div className="nd-form">
        <input
          placeholder="名称（如：家里 NAS）"
          value={form.name}
          onChange={(e) => setForm({ ...form, name: e.target.value })}
        />
        <input
          placeholder="地址 https://dav.example.com/dav"
          value={form.url}
          onChange={(e) => setForm({ ...form, url: e.target.value })}
        />
        <input
          placeholder="账号"
          value={form.username}
          onChange={(e) => setForm({ ...form, username: e.target.value })}
        />
        <input
          type="password"
          placeholder="密码"
          value={form.password}
          onChange={(e) => setForm({ ...form, password: e.target.value })}
        />
        <div className="nd-pane-actions">
          <button className="nd-btn nd-btn-primary" disabled={busy} onClick={() => void submit()}>
            {busy ? "验证中…" : "验证并保存"}
          </button>
          <button
            className="nd-btn"
            onClick={() =>
              setForm({ name: "OpenList", url: "http://127.0.0.1:5244/dav", username: form.username, password: form.password })
            }
          >
            OpenList 预设
          </button>
        </div>
      </div>
    </div>
  );
}

/** Emby / Jellyfin：账号密码登录。 */
function MediaServerPane({
  kind,
  onDone,
  onError,
}: {
  kind: "emby" | "jellyfin";
  onDone: () => void;
  onError: (s: string) => void;
}) {
  const [accounts, setAccounts] = useState<MediaServerAccount[]>([]);
  const [form, setForm] = useState({ name: "", url: "", username: "", password: "" });
  const [busy, setBusy] = useState(false);
  const label = kind === "emby" ? "Emby" : "Jellyfin";

  const load = () =>
    listMediaServerAccounts()
      .then((rows) => setAccounts(rows.filter((r) => r.kind === kind)))
      .catch(() => setAccounts([]));

  useEffect(() => {
    void load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [kind]);

  const submit = async () => {
    if (busy) return;
    if (!form.name.trim() || !form.url.trim()) {
      onError("名称与地址必填");
      return;
    }
    setBusy(true);
    try {
      await invoke("media_server_login", {
        kind,
        name: form.name,
        url: form.url,
        username: form.username,
        password: form.password,
        insecure: false,
      });
      setForm({ name: "", url: "", username: "", password: "" });
      await load();
      onDone();
    } catch (e) {
      onError(String(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="nd-pane">
      <p className="nd-pane-title">{label} 服务器</p>
      {accounts.length > 0 && (
        <ul className="nd-account-list">
          {accounts.map((a) => (
            <li key={a.id}>
              <span className="nd-account-name">{a.name}</span>
              <span className="nd-account-url">{a.url}</span>
            </li>
          ))}
        </ul>
      )}
      <div className="nd-form">
        <input placeholder="名称" value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} />
        <input
          placeholder="地址 http://192.168.1.2:8096"
          value={form.url}
          onChange={(e) => setForm({ ...form, url: e.target.value })}
        />
        <input
          placeholder="账号"
          value={form.username}
          onChange={(e) => setForm({ ...form, username: e.target.value })}
        />
        <input
          type="password"
          placeholder="密码"
          value={form.password}
          onChange={(e) => setForm({ ...form, password: e.target.value })}
        />
        <div className="nd-pane-actions">
          <button className="nd-btn nd-btn-primary" disabled={busy} onClick={() => void submit()}>
            {busy ? "连接中…" : "连接"}
          </button>
        </div>
      </div>
    </div>
  );
}
