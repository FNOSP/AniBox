import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { AppSettings } from "../../types";
import { SubtitleStyleSection } from "./SubtitleStyleSection";

type SubSource = {
  kind: string;
  name: string;
  token: string;
  useBuiltin: boolean;
  enabled: boolean;
};

const FIXED_SOURCES: SubSource[] = [
  { kind: "xunlei", name: "迅雷", token: "", useBuiltin: true, enabled: true },
  { kind: "assrt", name: "assrt", token: "", useBuiltin: true, enabled: true },
  { kind: "opensubtitles", name: "OpenSubtitles", token: "", useBuiltin: true, enabled: true },
  { kind: "acgrip", name: "ACG 论坛", token: "", useBuiltin: true, enabled: true },
  { kind: "subhd", name: "SubHD", token: "", useBuiltin: true, enabled: true },
  { kind: "guangya", name: "光鸭", token: "", useBuiltin: true, enabled: true },
];

export function SubtitlesTab({
  settings,
  onSettings,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const [subSources, setSubSources] = useState<SubSource[]>([]);
  const [credOpen, setCredOpen] = useState<"assrt" | "osub" | "acg" | "subhd" | null>(null);
  const [assrtToken, setAssrtToken] = useState("");
  const [osubKey, setOsubKey] = useState("");
  const [acgUser, setAcgUser] = useState("");
  const [acgPass, setAcgPass] = useState("");
  const [sbEmail, setSbEmail] = useState("");
  const [sbPass, setSbPass] = useState("");
  const [note, setNote] = useState<{ tone: "ok" | "err"; text: string } | null>(null);

  useEffect(() => {
    invoke<{ sources: SubSource[] }>("subtitle_sources_get")
      .then((r) => {
        if (Array.isArray(r?.sources)) setSubSources(r.sources);
      })
      .catch(() => {});
  }, []);

  const isEnabled = (kind: string) =>
    subSources.find((x) => x.kind === kind)?.enabled ?? true;

  const saveList = async (list: SubSource[]) => {
    try {
      await invoke("subtitle_sources_set", { sources: list });
    } catch (e) {
      setNote({ tone: "err", text: String(e) });
    }
  };

  const toggle = (kind: string) => {
    const cur = new Map(subSources.map((x) => [x.kind, x]));
    const next = FIXED_SOURCES.map((f) => {
      const old = cur.get(f.kind) ?? f;
      return old.kind === kind ? { ...old, enabled: !old.enabled } : old;
    });
    setSubSources(next);
    void saveList(next);
  };

  return (
    <div className="src-stack">
      <SubtitleStyleSection />

      <div className="sub-ctl-head">
        <span className="set-sec sub-ctl-title">在线字幕源</span>
      </div>

      <div className="set-group">
        {/* 迅雷 */}
        <div className="set-row">
          <div className="sub-item-info">
            <span className="sp-badge sp-xunlei">迅雷</span>
            <span className="set-desc">哈希精确匹配，免账号</span>
          </div>
          <button
            type="button"
            className={`set-sw${isEnabled("xunlei") ? " on" : ""}`}
            aria-pressed={isEnabled("xunlei")}
            aria-label="迅雷字幕源"
            onClick={() => toggle("xunlei")}
          />
        </div>

        {/* assrt */}
        <div className="set-row set-row-col">
          <div className="sub-item-top">
            <div className="sub-item-info">
              <span className="sp-badge sp-assrt">assrt</span>
              <span className="set-desc">中文字幕库</span>
            </div>
            <div className="sub-item-acts">
              <button
                type="button"
                className={`sub-cred-btn${settings.subAssrtTokenSet ? " on" : ""}`}
                onClick={() => setCredOpen(credOpen === "assrt" ? null : "assrt")}
              >
                {settings.subAssrtTokenSet ? "自定义密钥" : "内置密钥"}
              </button>
              <button
                type="button"
                className={`set-sw${isEnabled("assrt") ? " on" : ""}`}
                aria-pressed={isEnabled("assrt")}
                aria-label="assrt 字幕源"
                onClick={() => toggle("assrt")}
              />
            </div>
          </div>
          {credOpen === "assrt" && (
            <div className="sub-cred-form">
              <input
                className="set-input"
                autoFocus
                placeholder="assrt 自定义 Token（留空保存恢复内置）"
                value={assrtToken}
                onChange={(e) => setAssrtToken(e.target.value)}
              />
              <button
                type="button"
                className="set-btn primary"
                onClick={() => {
                  const val = assrtToken.trim();
                  onSettings({ subAssrtToken: val });
                  setAssrtToken("");
                  setCredOpen(null);
                  setNote({ tone: "ok", text: val ? "assrt 自定义密钥已保存" : "assrt 已恢复内置密钥" });
                }}
              >
                保存
              </button>
            </div>
          )}
        </div>

        {/* OpenSubtitles */}
        <div className="set-row set-row-col">
          <div className="sub-item-top">
            <div className="sub-item-info">
              <span className="sp-badge sp-osub">OpenSubs</span>
              <span className="set-desc">国际库，哈希精确匹配</span>
            </div>
            <div className="sub-item-acts">
              <button
                type="button"
                className={`sub-cred-btn${settings.subOsubKeySet ? " on" : ""}`}
                onClick={() => setCredOpen(credOpen === "osub" ? null : "osub")}
              >
                {settings.subOsubKeySet ? "自定义密钥" : "内置密钥"}
              </button>
              <button
                type="button"
                className={`set-sw${isEnabled("opensubtitles") ? " on" : ""}`}
                aria-pressed={isEnabled("opensubtitles")}
                aria-label="OpenSubtitles 字幕源"
                onClick={() => toggle("opensubtitles")}
              />
            </div>
          </div>
          {credOpen === "osub" && (
            <div className="sub-cred-form">
              <input
                className="set-input"
                autoFocus
                placeholder="OpenSubtitles API Key（留空保存恢复内置）"
                value={osubKey}
                onChange={(e) => setOsubKey(e.target.value)}
              />
              <button
                type="button"
                className="set-btn primary"
                onClick={() => {
                  const val = osubKey.trim();
                  onSettings({ subOsubKey: val });
                  setOsubKey("");
                  setCredOpen(null);
                  setNote({
                    tone: "ok",
                    text: val ? "OpenSubtitles 自定义密钥已保存" : "OpenSubtitles 已恢复内置密钥",
                  });
                }}
              >
                保存
              </button>
            </div>
          )}
        </div>

        {/* ACG 论坛 */}
        <div className="set-row set-row-col">
          <div className="sub-item-top">
            <div className="sub-item-info">
              <span className="sp-badge sp-assrt">ACG</span>
              <span className="set-desc">bbs.acgrip.com，附件下载需账号</span>
            </div>
            <div className="sub-item-acts">
              <button
                type="button"
                className={`sub-cred-btn${settings.acgUserSet ? " on" : ""}`}
                onClick={() => setCredOpen(credOpen === "acg" ? null : "acg")}
              >
                {settings.acgUserSet ? "已配账号" : "配置账号"}
              </button>
              <button
                type="button"
                className={`set-sw${isEnabled("acgrip") ? " on" : ""}`}
                aria-pressed={isEnabled("acgrip")}
                aria-label="ACG 论坛字幕源"
                onClick={() => toggle("acgrip")}
              />
            </div>
          </div>
          {credOpen === "acg" && (
            <div className="sub-cred-form">
              <input
                className="set-input"
                autoFocus
                placeholder="用户名"
                value={acgUser}
                onChange={(e) => setAcgUser(e.target.value)}
              />
              <input
                className="set-input"
                type="password"
                placeholder="密码"
                value={acgPass}
                onChange={(e) => setAcgPass(e.target.value)}
              />
              <button
                type="button"
                className="set-btn primary"
                onClick={() => {
                  const u = acgUser.trim();
                  const p = acgPass.trim();
                  if (u && !p) {
                    setNote({ tone: "err", text: "密码不能为空" });
                    return;
                  }
                  onSettings({ acgUser: u, acgPass: p });
                  setAcgUser("");
                  setAcgPass("");
                  setCredOpen(null);
                  setNote({ tone: "ok", text: u ? "ACG 账号已保存" : "ACG 已切换为游客模式" });
                }}
              >
                保存
              </button>
            </div>
          )}
        </div>

        {/* SubHD */}
        <div className="set-row set-row-col">
          <div className="sub-item-top">
            <div className="sub-item-info">
              <span className="sp-badge sp-assrt">SubHD</span>
              <span className="set-desc">subhd.me，下载需账号</span>
            </div>
            <div className="sub-item-acts">
              <button
                type="button"
                className={`sub-cred-btn${settings.subhdEmailSet ? " on" : ""}`}
                onClick={() => setCredOpen(credOpen === "subhd" ? null : "subhd")}
              >
                {settings.subhdEmailSet ? "已配账号" : "配置账号"}
              </button>
              <button
                type="button"
                className={`set-sw${isEnabled("subhd") ? " on" : ""}`}
                aria-pressed={isEnabled("subhd")}
                aria-label="SubHD 字幕源"
                onClick={() => toggle("subhd")}
              />
            </div>
          </div>
          {credOpen === "subhd" && (
            <div className="sub-cred-form">
              <input
                className="set-input"
                autoFocus
                placeholder="邮箱"
                value={sbEmail}
                onChange={(e) => setSbEmail(e.target.value)}
              />
              <input
                className="set-input"
                type="password"
                placeholder="密码"
                value={sbPass}
                onChange={(e) => setSbPass(e.target.value)}
              />
              <button
                type="button"
                className="set-btn primary"
                onClick={() => {
                  const em = sbEmail.trim();
                  const pw = sbPass.trim();
                  if (em && !pw) {
                    setNote({ tone: "err", text: "密码不能为空" });
                    return;
                  }
                  onSettings({ subhdEmail: em, subhdPass: pw });
                  setSbEmail("");
                  setSbPass("");
                  setCredOpen(null);
                  setNote({ tone: "ok", text: em ? "SubHD 账号已保存" : "SubHD 已清空账号" });
                }}
              >
                保存
              </button>
            </div>
          )}
        </div>

        {/* 光鸭 */}
        <div className="set-row">
          <div className="sub-item-info">
            <span className="sp-badge sp-guangya">光鸭</span>
            <span className="set-desc">匿名接口，按番号匹配</span>
          </div>
          <button
            type="button"
            className={`set-sw${isEnabled("guangya") ? " on" : ""}`}
            aria-pressed={isEnabled("guangya")}
            aria-label="光鸭字幕源"
            onClick={() => toggle("guangya")}
          />
        </div>
      </div>

      {note && <div className={`src-alert ${note.tone}`}>{note.text}</div>}
    </div>
  );
}
