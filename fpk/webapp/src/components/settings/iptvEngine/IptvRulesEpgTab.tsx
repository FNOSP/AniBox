// components/settings/iptvEngine/IptvRulesEpgTab.tsx —— EPG 节目单来源、频道别名统一、关键字分组、去后缀与多用户令牌管理。
import { useCallback, useEffect, useState } from "react";
import {
  Check as IcoCheck,
  Copy as IcoCopy,
  Plus as IcoPlus,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
} from "@/components/icons";
import { copyTextWithToast } from "../../../lib/builtinDanmu/logParser";
import {
  fetchIptvAliases,
  fetchIptvEpgSources,
  fetchIptvGroupRules,
  fetchIptvNameSuffixes,
  fetchIptvUsers,
  postIptvAliasAction,
  postIptvEpgAction,
  postIptvGroupRuleAction,
  postIptvUserAction,
  saveIptvNameSuffixes,
} from "../../../lib/builtinIptv/api";
import type {
  AkiraEpgResponse,
  AkiraGroupRule,
  AkiraUserTokenItem,
} from "../../../lib/builtinIptv/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSwitch } from "../SettingsControls";

export function IptvRulesEpgTab({
  canEdit,
  running,
  refreshTick,
}: {
  canEdit: boolean;
  running: boolean;
  refreshTick: number;
}) {
  const [epg, setEpg] = useState<AkiraEpgResponse | null>(null);
  const [aliases, setAliases] = useState<Record<string, string[]>>({});
  const [groupRules, setGroupRules] = useState<AkiraGroupRule[]>([]);
  const [suffixText, setSuffixText] = useState("");
  const [users, setUsers] = useState<AkiraUserTokenItem[]>([]);
  const [busy, setBusy] = useState(false);

  const [newEpgName, setNewEpgName] = useState("");
  const [newEpgUrl, setNewEpgUrl] = useState("");
  const [newAliasCanon, setNewAliasCanon] = useState("");
  const [newAliasList, setNewAliasList] = useState("");
  const [newRuleGroup, setNewRuleGroup] = useState("");
  const [newRuleKeywords, setNewRuleKeywords] = useState("");
  const [newUserName, setNewUserName] = useState("");

  const load = useCallback(async () => {
    if (!running) return;
    try {
      const [e, a, g, s, u] = await Promise.all([
        fetchIptvEpgSources().catch(() => null),
        fetchIptvAliases().catch(() => ({ data: {}, disabled: [] })),
        fetchIptvGroupRules().catch(() => []),
        fetchIptvNameSuffixes().catch(() => []),
        canEdit ? fetchIptvUsers().catch(() => ({ users: [], passSet: false })) : Promise.resolve({ users: [], passSet: false }),
      ]);
      setEpg(e);
      setAliases(a.data);
      setGroupRules(g);
      setSuffixText(s.join(", "));
      setUsers(u.users);
    } catch {
      /* ignore */
    }
  }, [running, canEdit]);

  useEffect(() => {
    void load();
  }, [load, refreshTick]);

  const origin = typeof window !== "undefined" ? window.location.origin : "";

  if (!running) {
    return (
      <SettingsGroup title="EPG 与清洗规则">
        <div className="spg-row is-block">
          <span className="spg-val-muted">请先启动内置直播源引擎</span>
        </div>
      </SettingsGroup>
    );
  }

  return (
    <div className="dme-tab-pane">
      {/* ── EPG 节目单来源 ── */}
      <SettingsGroup
        title="EPG 电子节目单聚合"
        action={
          canEdit && (
            <button
              type="button"
              className="spg-btn"
              disabled={busy}
              onClick={async () => {
                setBusy(true);
                try {
                  const res = await postIptvEpgAction({ action: "refresh" });
                  showAppToast(res.message || "已触发 EPG 后台刷新");
                } catch (e) {
                  showAppToast(`刷新失败：${e instanceof Error ? e.message : String(e)}`);
                } finally {
                  setBusy(false);
                }
              }}
            >
              <IcoRefresh size={13} />
              <span>立即刷新节目单</span>
            </button>
          )
        }
      >
        <SettingsRow
          label="启用外部 EPG 聚合"
          control={
            <SettingsSwitch
              ariaLabel="启用外部 EPG 聚合"
              checked={!!epg?.data?.enabled}
              disabled={!canEdit || busy}
              onChange={async (v) => {
                setBusy(true);
                try {
                  const next = await postIptvEpgAction({ action: "setEnabled", enabled: v });
                  setEpg((prev) => (prev ? { ...prev, data: next.data } : next));
                  showAppToast(v ? "已开启外部 EPG 聚合" : "已关闭外部 EPG 聚合");
                } finally {
                  setBusy(false);
                }
              }}
            />
          }
        />

        {(epg?.data?.sources || []).map((src, idx) => (
          <div key={`${src.url}-${idx}`} className="iptv-src-item">
            <div className="iptv-src-top">
              <div className="iptv-src-main">
                <div className="iptv-src-title-row">
                  <span className="iptv-src-name">{src.name}</span>
                  {(src.matchedCount ?? 0) > 0 && (
                    <span className="iptv-tag is-ok">匹配 {src.matchedCount} 台</span>
                  )}
                  {src.lastStatus && <span className="iptv-tag">{src.lastStatus}</span>}
                </div>
                <div className="iptv-src-url">{src.url}</div>
              </div>
              <div className="iptv-src-actions">
                <SettingsSwitch
                  ariaLabel={`启用 ${src.name}`}
                  checked={src.enabled}
                  disabled={!canEdit || busy}
                  onChange={async (v) => {
                    const next = await postIptvEpgAction({
                      action: "update",
                      index: idx,
                      fields: { enabled: v },
                    });
                    setEpg((prev) => (prev ? { ...prev, data: next.data } : next));
                  }}
                />
                {canEdit && (
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={async () => {
                      const next = await postIptvEpgAction({ action: "remove", index: idx });
                      setEpg((prev) => (prev ? { ...prev, data: next.data } : next));
                      showAppToast("已删除 EPG 源");
                    }}
                  >
                    <IcoTrash size={13} />
                  </button>
                )}
              </div>
            </div>
          </div>
        ))}

        {canEdit && (
          <div className="spg-row is-block">
            <div className="dme-form-grid">
              <div className="dme-form-cell">
                <label className="dme-form-label">EPG 名称</label>
                <input
                  className="spg-input"
                  placeholder="例如：112114 节目单"
                  value={newEpgName}
                  onChange={(e) => setNewEpgName(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">EPG XML 地址（支持 .xml / .xml.gz）</label>
                <input
                  className="spg-input"
                  placeholder="https://epg.112114.xyz/pp.xml"
                  value={newEpgUrl}
                  onChange={(e) => setNewEpgUrl(e.target.value)}
                />
              </div>
            </div>
            <div className="dme-toolbar" style={{ marginTop: 10 }}>
              <span />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={!newEpgName.trim() || !newEpgUrl.trim()}
                onClick={async () => {
                  try {
                    const next = await postIptvEpgAction({
                      action: "add",
                      source: { name: newEpgName.trim(), url: newEpgUrl.trim(), enabled: true },
                    });
                    setEpg((prev) => (prev ? { ...prev, data: next.data } : next));
                    setNewEpgName("");
                    setNewEpgUrl("");
                    showAppToast("已添加 EPG 节目单源");
                  } catch (e) {
                    showAppToast(`添加失败：${e instanceof Error ? e.message : String(e)}`);
                  }
                }}
              >
                <IcoPlus size={13} />
                <span>添加 EPG 源</span>
              </button>
            </div>
          </div>
        )}
      </SettingsGroup>

      {/* ── 频道名称去后缀 ── */}
      <SettingsGroup
        title="去除频道名称后缀"
        action={
          canEdit && (
            <button
              type="button"
              className="spg-btn is-primary"
              onClick={async () => {
                try {
                  const list = suffixText
                    .split(/[,，\n]/)
                    .map((s) => s.trim())
                    .filter(Boolean);
                  const saved = await saveIptvNameSuffixes(list);
                  setSuffixText(saved.join(", "));
                  showAppToast("已保存去后缀规则");
                } catch (e) {
                  showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
                }
              }}
            >
              <IcoCheck size={13} />
              <span>保存</span>
            </button>
          )
        }
      >
        <div className="spg-row is-block">
          <div className="dme-form-cell">
            <label className="dme-form-label">需剥离的末尾后缀（逗号分隔，例如 HD, 超清, 备用, 1080P）</label>
            <input
              className="spg-input"
              disabled={!canEdit}
              placeholder="HD, 超清, 标清, 备用"
              value={suffixText}
              onChange={(e) => setSuffixText(e.target.value)}
            />
          </div>
        </div>
      </SettingsGroup>

      {/* ── 频道别名统一 ── */}
      <SettingsGroup title={`频道别名规则（${Object.keys(aliases).length} 条）`}>
        {Object.entries(aliases).map(([canon, list]) => (
          <div key={canon} className="iptv-src-item">
            <div className="iptv-src-top">
              <div className="iptv-src-main">
                <span className="iptv-src-name">{canon}</span>
                <span className="iptv-preset-desc">{list.join(" / ")}</span>
              </div>
              {canEdit && (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={async () => {
                    const next = await postIptvAliasAction({ action: "removeRule", canonical: canon });
                    setAliases(next.data);
                    showAppToast(`已删除别名「${canon}」`);
                  }}
                >
                  <IcoTrash size={13} />
                </button>
              )}
            </div>
          </div>
        ))}
        {canEdit && (
          <div className="spg-row is-block">
            <div className="dme-form-grid">
              <div className="dme-form-cell">
                <label className="dme-form-label">规范台名</label>
                <input
                  className="spg-input"
                  placeholder="例如：CCTV-5+"
                  value={newAliasCanon}
                  onChange={(e) => setNewAliasCanon(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">匹配别名（逗号分隔）</label>
                <input
                  className="spg-input"
                  placeholder="例如：央视5+, 体育赛事, CCTV5Plus"
                  value={newAliasList}
                  onChange={(e) => setNewAliasList(e.target.value)}
                />
              </div>
            </div>
            <div className="dme-toolbar" style={{ marginTop: 10 }}>
              <span />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={!newAliasCanon.trim() || !newAliasList.trim()}
                onClick={async () => {
                  try {
                    const next = await postIptvAliasAction({
                      action: "setRule",
                      canonical: newAliasCanon.trim(),
                      aliases: newAliasList.trim(),
                    });
                    setAliases(next.data);
                    setNewAliasCanon("");
                    setNewAliasList("");
                    showAppToast("已保存频道别名规则");
                  } catch (e) {
                    showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
                  }
                }}
              >
                <IcoPlus size={13} />
                <span>添加别名</span>
              </button>
            </div>
          </div>
        )}
      </SettingsGroup>

      {/* ── 关键字自动分组 ── */}
      <SettingsGroup title={`关键字自动分组规则（${groupRules.length} 条）`}>
        {groupRules.map((rule) => (
          <div key={rule.group} className="iptv-src-item">
            <div className="iptv-src-top">
              <div className="iptv-src-main">
                <span className="iptv-src-name">{rule.group}</span>
                <span className="iptv-preset-desc">{(rule.keywords || []).join(" / ")}</span>
              </div>
              {canEdit && (
                <button
                  type="button"
                  className="spg-btn"
                  onClick={async () => {
                    const next = await postIptvGroupRuleAction({
                      action: "removeRule",
                      group: rule.group,
                    });
                    setGroupRules(next);
                    showAppToast(`已删除分组规则「${rule.group}」`);
                  }}
                >
                  <IcoTrash size={13} />
                </button>
              )}
            </div>
          </div>
        ))}
        {canEdit && (
          <div className="spg-row is-block">
            <div className="dme-form-grid">
              <div className="dme-form-cell">
                <label className="dme-form-label">目标分组</label>
                <input
                  className="spg-input"
                  placeholder="例如：体育赛事"
                  value={newRuleGroup}
                  onChange={(e) => setNewRuleGroup(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-form-label">关键字（逗号分隔）</label>
                <input
                  className="spg-input"
                  placeholder="例如：体育, NBA, 足球, FIFA"
                  value={newRuleKeywords}
                  onChange={(e) => setNewRuleKeywords(e.target.value)}
                />
              </div>
            </div>
            <div className="dme-toolbar" style={{ marginTop: 10 }}>
              <span />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={!newRuleGroup.trim() || !newRuleKeywords.trim()}
                onClick={async () => {
                  try {
                    const kws = newRuleKeywords
                      .split(/[,，\n]/)
                      .map((s) => s.trim())
                      .filter(Boolean);
                    const next = await postIptvGroupRuleAction({
                      action: "setRule",
                      group: newRuleGroup.trim(),
                      keywords: kws,
                    });
                    setGroupRules(next);
                    setNewRuleGroup("");
                    setNewRuleKeywords("");
                    showAppToast("已添加分组规则");
                  } catch (e) {
                    showAppToast(`添加失败：${e instanceof Error ? e.message : String(e)}`);
                  }
                }}
              >
                <IcoPlus size={13} />
                <span>添加分组规则</span>
              </button>
            </div>
          </div>
        )}
      </SettingsGroup>

      {/* ── 多用户访问令牌（一人一源）── */}
      {canEdit && (
        <SettingsGroup title={`用户访问令牌（一人一源，共 ${users.length} 个）`}>
          {users.map((u) => {
            const subUrl = `${origin}/iptv/u/${u.token}/interface.m3u`;
            return (
              <div key={u.id} className="iptv-src-item">
                <div className="iptv-src-top">
                  <div className="iptv-src-main">
                    <div className="iptv-src-title-row">
                      <span className="iptv-src-name">{u.name}</span>
                      {u.profile && <span className="iptv-tag">档：{u.profile}</span>}
                    </div>
                    <div className="iptv-src-url">{subUrl}</div>
                  </div>
                  <div className="iptv-src-actions">
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={() => void copyTextWithToast(subUrl, `${u.name} 专属订阅`)}
                    >
                      <IcoCopy size={13} />
                      <span>复制</span>
                    </button>
                    <button
                      type="button"
                      className="spg-btn"
                      onClick={async () => {
                        await postIptvUserAction({ action: "remove", id: u.id });
                        showAppToast(`已移除用户「${u.name}」`);
                        await load();
                      }}
                    >
                      <IcoTrash size={13} />
                    </button>
                  </div>
                </div>
              </div>
            );
          })}
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <input
                className="spg-input"
                placeholder="新增共享用户名称（如：卧室电视、手机）"
                value={newUserName}
                onChange={(e) => setNewUserName(e.target.value)}
              />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={!newUserName.trim()}
                onClick={async () => {
                  try {
                    await postIptvUserAction({
                      action: "add",
                      user: { name: newUserName.trim(), enabled: true },
                    });
                    setNewUserName("");
                    showAppToast("已生成用户专属订阅令牌");
                    await load();
                  } catch (e) {
                    showAppToast(`创建失败：${e instanceof Error ? e.message : String(e)}`);
                  }
                }}
              >
                <IcoPlus size={13} />
                <span>生成令牌</span>
              </button>
            </div>
          </div>
        </SettingsGroup>
      )}
    </div>
  );
}
