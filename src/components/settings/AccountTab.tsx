import { useEffect, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import type { Config } from "../../types";

export function AccountTab({
  loggedIn,
  onLogout,
  onLogin,
}: {
  loggedIn: boolean;
  onLogout: () => void;
  onLogin?: () => void;
}) {
  const [user, setUser] = useState("");
  const [server, setServer] = useState("");
  const [confirmLogout, setConfirmLogout] = useState(false);

  useEffect(() => {
    let alive = true;
    invoke<Config>("get_config")
      .then((c) => {
        if (!alive) return;
        setUser(c.username);
        setServer(c.server);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, []);

  return (
    <>
      <div className="set-sec">飞牛影视账号</div>
      <div className="set-row">
        <span className="set-k">当前账号</span>
        <span className="set-v">{loggedIn ? user || "—" : "未登录"}</span>
      </div>
      <div className="set-row">
        <span className="set-k">服务器</span>
        <span className="set-v">{server || "—"}</span>
      </div>
      {/* [lc-1623] 飞牛未登录（游客态）→ 给「登录飞牛」入口；已登录 → 仍是「退出登录」。
          BGM 追番与飞牛已解耦，未登录飞牛不影响 BGM。 */}
      {loggedIn ? (
        <div className="set-row">
          <span className="set-k">退出登录</span>
          {confirmLogout ? (
            <div className="set-confirm">
              <span className="set-confirm-q">退出后需重新登录，确定？</span>
              <button className="set-btn" onClick={() => setConfirmLogout(false)}>
                取消
              </button>
              <button
                className="set-btn danger"
                onClick={() => {
                  setConfirmLogout(false);
                  onLogout();
                }}
              >
                确定退出
              </button>
            </div>
          ) : (
            <button className="set-btn danger" onClick={() => setConfirmLogout(true)}>
              退出登录
            </button>
          )}
        </div>
      ) : (
        <div className="set-row">
          <div>
            <span className="set-k">飞牛登录</span>
            <div className="set-desc">未登录飞牛时，Bangumi 追番等功能仍照常可用</div>
          </div>
          <button className="set-btn" onClick={() => onLogin?.()}>
            登录飞牛
          </button>
        </div>
      )}
    </>
  );
}
