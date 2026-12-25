import { useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import {
  Plus as IcoPlusL,
  RefreshCw as IcoRefreshL,
  Trash2 as IcoTrashL,
} from "@/components/icons";
import type {
  MediaServerAccount,
  MediaServerForm,
  WebdavAccount,
  WebdavForm,
} from "./cloudTypes";

/** [lc-2232] 百度 Cookie 手工登录（扫码链路上游固定回 310005，改走可验证路径）。
    做法：贴完整 Cookie → 后端调 xpan/nas?method=uinfo 验一次 → 通过才落盘。 */
export function CookieLogin({ onSaved }: { onSaved: () => void }) {
  const [open, setOpen] = useState(false);
  const [text, setText] = useState("");
  const [busy, setBusy] = useState(false);
  const [msg, setMsg] = useState("");
  const [err, setErr] = useState("");

  const submit = async () => {
    if (busy || !text.trim()) return;
    setBusy(true);
    setErr("");
    setMsg("");
    try {
      const r = await invoke<{ ok: boolean; userName: string }>("cloud_login_cookie", {
        provider: "baidu",
        cookies: text,
      });
      setMsg(`登录成功：${r.userName}`);
      setText("");
      setOpen(false);
      onSaved();
    } catch (e) {
      setErr(String(e));
    } finally {
      setBusy(false);
    }
  };

  if (!open) {
    return (
      <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
        <button
          className="c115-mini"
          onClick={() => setOpen(true)}
          title="扫码失败时可用浏览器 Cookie 登录"
        >
          改用 Cookie 登录
        </button>
        {msg && <span className="c115-dim">{msg}</span>}
      </div>
    );
  }

  return (
    <div className="c115-wdform" style={{ width: "100%" }}>
      <p className="hint" style={{ margin: 0 }}>
        打开 pan.baidu.com 并登录，按 F12 → Network → 任选一个请求 → 复制请求头里完整的 Cookie 值
      </p>
      <textarea
        className="set-input"
        style={{ minHeight: 76, resize: "vertical", fontFamily: "monospace", fontSize: 12 }}
        placeholder="BDUSS=xxxx; STOKEN=yyyy; ..."
        value={text}
        onChange={(e) => setText(e.target.value)}
        spellCheck={false}
      />
      <div className="c115-wdform-btns">
        <button className="c115-mini" disabled={busy || !text.trim()} onClick={() => void submit()}>
          {busy ? "校验中…" : "校验并保存"}
        </button>
        <button
          className="c115-mini"
          onClick={() => {
            setOpen(false);
            setErr("");
          }}
        >
          取消
        </button>
      </div>
      {err && <p className="c115-err">{err}</p>}
    </div>
  );
}

/** WebDAV 账号管理与添加表单（未连接时展示） */
export function WebdavAccountManager({
  accounts,
  form,
  setForm,
  onPick,
  onAdd,
  onDelete,
}: {
  accounts: WebdavAccount[];
  form: WebdavForm | null;
  setForm: (f: WebdavForm | null) => void;
  onPick: (id: string) => void;
  onAdd: () => void | Promise<void>;
  onDelete: (id: string) => void | Promise<void>;
}) {
  return (
    <div className="c115-login">
      <div className="c115-wdlist">
        {accounts.map((a) => (
          <div key={a.id} className="c115-wdrow">
            <button type="button" className="c115-wdpick" onClick={() => onPick(a.id)}>
              <span className="c115-wdname">{a.name}</span>
              <span className="c115-wdurl">{a.url}</span>
            </button>
            <button
              className="c115-mini danger"
              title="删除账号"
              onClick={() => void onDelete(a.id)}
            >
              <IcoTrashL size={13} strokeWidth={2} />
            </button>
          </div>
        ))}
        {accounts.length === 0 && (
          <>
            <p className="c115-login-title">还没有 WebDAV 账号</p>
            <p className="hint">支持 NAS / OpenList(alist) / 坚果云等任意 WebDAV 服务</p>
          </>
        )}
      </div>
      {form ? (
        <div className="c115-wdform">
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
            value={form.user}
            onChange={(e) => setForm({ ...form, user: e.target.value })}
          />
          <input
            placeholder="密码"
            type="password"
            value={form.pass}
            onChange={(e) => setForm({ ...form, pass: e.target.value })}
          />
          <div className="c115-wdform-btns">
            <button className="c115-mini" onClick={() => void onAdd()}>
              验证并保存
            </button>
            <button
              className="c115-mini"
              onClick={() =>
                setForm({
                  name: "OpenList",
                  url: "http://127.0.0.1:5244/dav",
                  user: form.user,
                  pass: form.pass,
                })
              }
            >
              OpenList 预设
            </button>
            <button className="c115-mini" onClick={() => setForm(null)}>
              取消
            </button>
          </div>
          <p className="c115-dim">
            OpenList / alist：地址填 <code>http://主机:5244/dav</code>，账号密码为 OpenList 的
            WebDAV 凭据。
          </p>
        </div>
      ) : (
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
          <button
            className="c115-mini"
            onClick={() => setForm({ name: "", url: "", user: "", pass: "" })}
          >
            <IcoPlusL size={13} strokeWidth={2} /> 添加 WebDAV 账号
          </button>
          <button
            className="c115-mini"
            onClick={() =>
              setForm({ name: "OpenList", url: "http://127.0.0.1:5244/dav", user: "", pass: "" })
            }
          >
            OpenList 预设
          </button>
        </div>
      )}
      <p className="c115-dim">
        密码用本机 AES-256-GCM 加密存储（enc:v1），不会上传到任何服务器。
      </p>
    </div>
  );
}

/** [lc-2345] Emby / Jellyfin 账号管理与添加表单（未连接时展示） */
export function MediaServerAccountManager({
  kind,
  accounts,
  form,
  setForm,
  onConnect,
  onAdd,
  onDelete,
}: {
  kind: "emby" | "jellyfin";
  accounts: MediaServerAccount[];
  form: MediaServerForm | null;
  setForm: (f: MediaServerForm | null) => void;
  onConnect: (id: string) => void | Promise<void>;
  onAdd: () => void | Promise<void>;
  onDelete: (id: string) => void | Promise<void>;
}) {
  const mine = accounts.filter((a) => a.kind === kind);
  const label = kind === "emby" ? " Emby " : " Jellyfin ";
  return (
    <div className="c115-login">
      <div className="c115-wdlist">
        {mine.map((a) => (
          <div key={a.id} className="c115-wdrow">
            <button type="button" className="c115-wdpick" onClick={() => void onConnect(a.id)}>
              <span className="c115-wdname">{a.name}</span>
              <span className="c115-wdurl">
                {a.url} · {a.username}
              </span>
            </button>
            <button
              className="c115-mini danger"
              title="删除账号"
              onClick={() => void onDelete(a.id)}
            >
              <IcoTrashL size={13} strokeWidth={2} />
            </button>
          </div>
        ))}
        {mine.length === 0 && (
          <>
            <p className="c115-login-title">还没有{label}账号</p>
            <p className="hint">
              填服务器地址（如 <code>http://192.168.1.10:8096</code>
              ）与账号密码，验证通过后即可浏览媒体库
            </p>
          </>
        )}
      </div>
      {form && form.kind === kind ? (
        <div className="c115-wdform">
          <input
            placeholder="名称（如：家里 Emby，可留空）"
            value={form.name}
            onChange={(e) => setForm({ ...form, name: e.target.value })}
          />
          <input
            placeholder={
              kind === "emby" ? "地址 http://主机:8096" : "地址 http://主机:8096/jellyfin 视部署而定"
            }
            value={form.url}
            onChange={(e) => setForm({ ...form, url: e.target.value })}
          />
          <input
            placeholder="用户名"
            value={form.user}
            onChange={(e) => setForm({ ...form, user: e.target.value })}
          />
          <input
            placeholder="密码"
            type="password"
            value={form.pass}
            onChange={(e) => setForm({ ...form, pass: e.target.value })}
          />
          <label className="c115-dim" style={{ display: "flex", alignItems: "center", gap: 6 }}>
            <input
              type="checkbox"
              checked={form.insecure}
              onChange={(e) => setForm({ ...form, insecure: e.target.checked })}
            />
            跳过 HTTPS 证书校验（自签证书 / 内网部署勾选）
          </label>
          <div className="c115-wdform-btns">
            <button className="c115-mini" onClick={() => void onAdd()}>
              登录并保存
            </button>
            <button className="c115-mini" onClick={() => setForm(null)}>
              取消
            </button>
          </div>
          <p className="c115-dim">
            地址不带尾斜杠；自签 HTTPS 证书也可用。登录会真实请求一次服务器，失败会直接显示原因。
          </p>
        </div>
      ) : (
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
          <button
            className="c115-mini"
            onClick={() =>
              setForm({ kind, name: "", url: "", user: "", pass: "", insecure: false })
            }
          >
            <IcoPlusL size={13} strokeWidth={2} /> 添加{label}账号
          </button>
        </div>
      )}
      <p className="c115-dim">
        密码与 AccessToken 用本机 AES-256-GCM 加密存储（enc:v1），不会上传到任何服务器。
      </p>
    </div>
  );
}

/** 扫码登录（网盘厂商） */
export function CloudQrLoginBox({
  provider,
  image,
  message,
  phase,
  secondsLeft,
  onRefreshQr,
  onCookieSaved,
}: {
  provider: string;
  image: string;
  message: string;
  phase: string;
  secondsLeft: number;
  onRefreshQr: () => void;
  onCookieSaved: () => void;
}) {
  return (
    <div className="c115-login">
      {image ? (
        <>
          <div className="c115-qrwrap">
            <img className="c115-qr" src={image} alt="登录二维码" />
          </div>
          <p className={`c115-qrmsg${phase === "error" ? " err" : ""}`}>
            {message}
            {phase !== "success" && secondsLeft > 0 ? ` · ${secondsLeft}s 后自动刷新` : ""}
          </p>
        </>
      ) : (
        <div className="c115-qrwrap">
          <div className="c115-qr" aria-hidden="true" />
        </div>
      )}
      {!image && message && (
        <p className={`c115-qrmsg${phase === "error" ? " err" : ""}`}>{message}</p>
      )}
      <button className="c115-mini" onClick={onRefreshQr} disabled={phase === "loading"}>
        <IcoRefreshL size={13} strokeWidth={2} /> 刷新二维码
      </button>
      {provider === "baidu" && <CookieLogin onSaved={onCookieSaved} />}
      <p className="c115-dim">
        登录凭据只保存在本机（{provider === "115" ? "cloud115.json" : "direct-cloud-auth.json"}
        ），不会上传到任何服务器。
      </p>
    </div>
  );
}
