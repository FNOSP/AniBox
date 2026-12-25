import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import type { AppSettings } from "../../../types";
import { stripDdUid, type DdSource, type DdSourceItem } from "./danmuTypes";

export function DanmuDandanSection({
  settings,
  onSettings,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const mountedRef = useRef(true);
  const ddUidRef = useRef(1);
  const nextDdUid = () => ddUidRef.current++;

  const [ddSources, setDdSources] = useState<DdSourceItem[]>([]);
  const [ddNewName, setDdNewName] = useState("");
  const [ddNewUrl, setDdNewUrl] = useState("");
  const [ddCredId, setDdCredId] = useState("");
  const [ddCredSecret, setDdCredSecret] = useState("");
  const [ddNote, setDdNote] = useState("");

  useEffect(() => {
    mountedRef.current = true;
    invoke<{ sources: DdSource[] }>("danmaku_sources_get")
      .then((r) => {
        if (!mountedRef.current) return;
        if (Array.isArray(r?.sources)) {
          setDdSources(r.sources.map((s) => ({ ...s, _uid: nextDdUid() })));
        }
      })
      .catch((e) => {
        if (mountedRef.current) setDdNote(String(e));
      });
    return () => {
      mountedRef.current = false;
    };
  }, []);

  const saveDdSources = async (list: DdSourceItem[]) => {
    try {
      await invoke("danmaku_sources_set", { sources: stripDdUid(list) });
      if (mountedRef.current) setDdNote(`已保存 ${list.length} 条（重启播放器生效）`);
    } catch (e) {
      if (mountedRef.current) setDdNote(String(e));
    }
  };

  const addDdSource = async () => {
    const url = ddNewUrl.trim().replace(/\/+$/, "");
    if (!url) return;
    if (!/^https?:\/\//.test(url)) {
      setDdNote("地址必须以 http(s):// 开头");
      return;
    }
    if (ddSources.some((s) => s.baseUrl === url)) {
      setDdNote("该地址已在列表中");
      return;
    }
    if (ddSources.length >= 12) {
      setDdNote("最多 12 条");
      return;
    }
    const next: DdSourceItem[] = [
      ...ddSources,
      { name: ddNewName.trim() || url, baseUrl: url, enabled: true, _uid: nextDdUid() },
    ];
    setDdSources(next);
    setDdNewName("");
    setDdNewUrl("");
    await saveDdSources(next);
  };

  return (
    <div className="set-row set-row-col">
      <span className="set-k">弹弹play 兼容源</span>
      <div className="set-desc">
        弹弹play 弹幕库来源（弹弹play API 兼容端点），与自建弹幕接口、B 站三源叠加。
        自上而下为优先级，请求失败自动切下一个；自定义源需兼容 dandanplay 开放 API。
        修改后需重启播放器（mpv）生效。列表存本机 danmaku-api-sources.json。
      </div>
      {ddSources.map((s, i) => (
        <div key={s._uid} style={{ display: "flex", alignItems: "center", gap: 8, width: "100%" }}>
          <button
            type="button"
            className={`set-sw${s.enabled ? " on" : ""}`}
            aria-pressed={s.enabled}
            aria-label={`${s.name} 启停`}
            style={{ flexShrink: 0 }}
            onClick={() => {
              const next = ddSources.map((x, j) => (j === i ? { ...x, enabled: !x.enabled } : x));
              setDdSources(next);
              void saveDdSources(next);
            }}
          />
          <input
            className="set-input"
            style={{ width: 136, flexShrink: 0 }}
            value={s.name}
            placeholder="名称"
            onChange={(e) => {
              const next = ddSources.map((x, j) =>
                j === i ? { ...x, name: e.target.value } : x,
              );
              setDdSources(next);
            }}
            onBlur={() => void saveDdSources(ddSources)}
          />
          <input
            className="set-input"
            style={{ flex: 1, minWidth: 0 }}
            value={s.baseUrl}
            placeholder="https://…（dandanplay 兼容 API）"
            onChange={(e) => {
              const next = ddSources.map((x, j) =>
                j === i ? { ...x, baseUrl: e.target.value } : x,
              );
              setDdSources(next);
            }}
            onBlur={() => void saveDdSources(ddSources)}
          />
          <button
            className="set-btn"
            style={{ flexShrink: 0 }}
            title="上移（提高优先级）"
            disabled={i === 0}
            onClick={() => {
              const next = ddSources.slice();
              [next[i - 1], next[i]] = [next[i], next[i - 1]];
              setDdSources(next);
              void saveDdSources(next);
            }}
          >
            ↑
          </button>
          <button
            className="set-btn"
            style={{ flexShrink: 0 }}
            title="删除此源"
            onClick={() => {
              const next = ddSources.filter((_, j) => j !== i);
              setDdSources(next);
              void saveDdSources(next);
            }}
          >
            ✕
          </button>
        </div>
      ))}
      <div className="set-actions">
        <input
          className="set-input"
          style={{ flex: "0 0 150px" }}
          placeholder="新源名称"
          value={ddNewName}
          onChange={(e) => setDdNewName(e.target.value)}
        />
        <input
          className="set-input"
          style={{ flex: 1 }}
          placeholder="https://…（dandanplay 兼容 API 根地址）"
          value={ddNewUrl}
          onChange={(e) => setDdNewUrl(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter") void addDdSource();
          }}
        />
        <button className="set-btn" disabled={!ddNewUrl.trim()} onClick={() => void addDdSource()}>
          添加
        </button>
        <span className="set-note">{ddNote}</span>
      </div>
      {/* [lc-1788] 弹弹play 自定义凭证：受控输入 + 成对校验未通过时不覆盖已保存凭证 */}
      <div className="set-row" style={{ flexWrap: "wrap" }}>
        <span className="set-k" style={{ flex: "0 0 100%" }}>
          弹弹play 自定义凭证
        </span>
        <input
          className="set-input"
          style={{ flex: 1 }}
          value={ddCredId}
          placeholder={
            settings.danmuDdAppIdSet
              ? "AppId 已设置（清空两个框并保存 = 恢复内置）"
              : "AppId（留空 = 使用内置共享凭证）"
          }
          onChange={(e) => setDdCredId(e.target.value)}
        />
        <input
          className="set-input"
          style={{ flex: 1 }}
          value={ddCredSecret}
          placeholder={settings.danmuDdSecretSet ? "Secret 已设置" : "Secret（留空 = 内置）"}
          onChange={(e) => setDdCredSecret(e.target.value)}
        />
        <button
          className="set-btn"
          onClick={() => {
            const id = ddCredId.trim();
            const secret = ddCredSecret.trim();
            if ((id && !secret) || (!id && secret)) {
              setDdNote("AppId 与 Secret 需成对填写；本次未保存");
              return;
            }
            onSettings({ danmuDdAppId: id, danmuDdSecret: secret });
            setDdCredId("");
            setDdCredSecret("");
            setDdNote(
              id && secret
                ? "已启用自定义凭证（优先于内置，重启播放器生效）"
                : "已清空自定义凭证，恢复内置共享（重启播放器生效）",
            );
          }}
        >
          保存凭证
        </button>
      </div>
    </div>
  );
}
