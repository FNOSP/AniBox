import { useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { Ban as IcoBan, CheckCircle2 as IcoOk } from "@/components/icons";
import type { AppSettings } from "../../../types";

/** [lc-2364] Pixiv 相关设置已随图库页一起搁置隐藏（保留代码以便按需恢复）。 */
export function DanmuPixivSection({
  settings,
  onSettings,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const [pixivCookie, setPixivCookie] = useState(() => settings.pixivCookie ?? "");
  const [pixivNote, setPixivNote] = useState("");
  const [pixivProxy, setPixivProxy] = useState(() => settings.pixivProxy ?? "");
  const [pixivTestBusy, setPixivTestBusy] = useState(false);
  const [pixivTestResult, setPixivTestResult] = useState<{
    ok: boolean;
    ms: number;
    items?: number;
    error?: string;
    via: string;
    proxy: string;
  } | null>(null);

  return (
    <div style={{ display: "none" }}>
      <div className="set-sec">Pixiv 登录（可选）</div>
      <div className="set-row set-row-col">
        <span className="set-k">登录凭据</span>
        <div className="set-desc">
          排行、搜索、详情无需登录即可浏览。关注新作需要你自己的 Pixiv 登录状态。
          在浏览器登录 pixiv 后，从开发者工具 → Application → Cookies 复制整段
          Cookie 粘到下面。仅保存在本机，不会上传也不会写进日志。
        </div>
        <input
          className="set-input"
          type="password"
          placeholder="粘贴 Cookies（含 PHPSESSID=… 的整段）"
          value={pixivCookie}
          onChange={(e) => setPixivCookie(e.target.value)}
          onBlur={() => {
            const v = pixivCookie.trim();
            if (v !== (settings.pixivCookie ?? "")) {
              onSettings({ pixivCookie: v });
            }
          }}
        />
        <div style={{ display: "flex", gap: 8, flexWrap: "wrap" }}>
          <button
            className="set-btn"
            onClick={async () => {
              try {
                const r = await invoke<{ ok: boolean; hint: string }>("pixiv_login_window");
                setPixivNote(r.hint || "已打开登录窗口");
              } catch (e) {
                setPixivNote(String(e));
              }
            }}
          >
            一键登录（推荐）
          </button>
          <button
            className="set-btn"
            disabled={!settings.pixivCookie}
            onClick={() => {
              void invoke("pixiv_logout").then(() => {
                setPixivCookie("");
                onSettings({ pixivCookie: "" });
                setPixivNote("已退出");
              });
            }}
          >
            退出
          </button>
        </div>
        {pixivNote && <div className="set-note">{pixivNote}</div>}
      </div>
      <div className="set-row set-row-col">
        <span className="set-k">访问代理</span>
        <div className="set-desc">
          本机到 pixiv 的连接可能在 TLS 握手阶段被中断，此时需要代理才能加载排行与搜索。
          图片不需要代理（走自建镜像）。格式：http://127.0.0.1:端口 或 socks5://…
          留空则不启用。
        </div>
        <input
          className="set-input"
          placeholder="http://127.0.0.1:7890"
          value={pixivProxy}
          onChange={(e) => setPixivProxy(e.target.value)}
          onBlur={() => {
            const v = pixivProxy.trim();
            if (v !== (settings.pixivProxy ?? "")) {
              onSettings({ pixivProxy: v });
            }
          }}
        />
        <div style={{ display: "flex", gap: 8, alignItems: "center", flexWrap: "wrap" }}>
          <button
            className="set-btn"
            disabled={pixivTestBusy}
            onClick={async () => {
              setPixivTestBusy(true);
              setPixivTestResult(null);
              try {
                const r = await invoke<{
                  ok: boolean;
                  ms: number;
                  items?: number;
                  error?: string;
                  via: string;
                  proxy: string;
                }>("pixiv_test", { proxyOverride: pixivProxy.trim() || null });
                setPixivTestResult(r);
              } catch (e) {
                setPixivTestResult({
                  ok: false,
                  ms: 0,
                  error: String(e),
                  via: "未知",
                  proxy: "",
                });
              } finally {
                setPixivTestBusy(false);
              }
            }}
          >
            {pixivTestBusy ? "测试中…" : "测试连通性"}
          </button>
          {pixivTestResult && (
            <span
              className="set-desc"
              style={{ color: pixivTestResult.ok ? "var(--accent)" : "var(--danger)" }}
            >
              {pixivTestResult.ok ? (
                <>
                  <IcoOk size={13} style={{ marginRight: 4 }} />
                  通（{pixivTestResult.via}，{pixivTestResult.ms}ms，{pixivTestResult.items ?? 0}{" "}
                  条）
                </>
              ) : (
                <>
                  <IcoBan size={13} style={{ marginRight: 4 }} />
                  不通（{pixivTestResult.via}，{pixivTestResult.ms}ms）
                </>
              )}
            </span>
          )}
        </div>
        {pixivTestResult && !pixivTestResult.ok && pixivTestResult.error && (
          <div className="set-desc" style={{ color: "var(--muted)", wordBreak: "break-all" }}>
            {pixivTestResult.error}
          </div>
        )}
      </div>
    </div>
  );
}
