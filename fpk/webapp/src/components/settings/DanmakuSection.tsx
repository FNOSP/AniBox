// components/settings/DanmakuSection.tsx —— 「弹幕」设置分组。
// 包含：弹幕显示与样式（与播放页 DanmakuEngine 同源）、屏蔽规则（多用户独立持久化）
// 与三弹幕源配置（自建 danmu_api 测试/逐层诊断、弹弹play 凭证与自检、B站扫码/手动 Cookie）。
import { useCallback, useEffect, useRef, useState } from "react";
import {
  Check as IcoCheck,
  KeyRound as IcoKey,
  QrCode as IcoQr,
  RotateCcw as IcoReset,
  ShieldAlert as IcoDiag,
} from "@/components/icons";
import { DEFAULT_DANMAKU_STYLE, type DanmakuStyle } from "../../player/danmaku/DanmakuEngine";
import { DanmakuService } from "../../player/danmaku/DanmakuService";
import {
  DANMAKU_BLOCK_OPTIONS,
  buildQrDataUrl,
  clearBiliCookie,
  diagDanmuApiConnection,
  fetchBiliStatus,
  fetchDanmakuServerSnapshot,
  fetchDandanplayStatus,
  generateBiliQr,
  pollBiliQr,
  saveBiliManualCookie,
  saveDandanplayCredentials,
  saveDandanplayEnabled,
  saveDanmakuFilterSettings,
  saveDanmuApiSettings,
  testDandanplayConnection,
  testDanmuApiConnection,
  type BiliCookieStatusInfo,
  type DandanplayStatusInfo,
  type DanmakuBlockKey,
  type DanmuDiagReport,
} from "../../lib/danmakuConfigApi";
import { showAppToast } from "../../lib/metaApply";
import {
  SettingsGroup,
  SettingsRow,
  SettingsSegmented,
  SettingsSlider,
  SettingsSwitch,
} from "./SettingsControls";
import { useSourceEnableConfirm } from "./SourceDisclaimerModal";

const SPEED_OPTIONS = [
  { value: "11", label: "慢" },
  { value: "8", label: "标准" },
  { value: "6", label: "快" },
];

const AREA_OPTIONS = [
  { value: "0.25", label: "1/4" },
  { value: "0.5", label: "半屏" },
  { value: "0.85", label: "3/4" },
  { value: "1", label: "全屏" },
];

function nearestSpeedKey(sec: number): string {
  if (sec >= 9.5) return "11";
  if (sec <= 7) return "6";
  return "8";
}

function nearestAreaKey(area: number): string {
  if (area <= 0.35) return "0.25";
  if (area <= 0.65) return "0.5";
  if (area <= 0.92) return "0.85";
  return "1";
}

function maskAppId(id: string): string {
  if (!id) return "";
  if (id.length <= 4) return "****";
  return `${id.slice(0, 2)}****${id.slice(-2)}`;
}

export function DanmakuSection({
  canEditSources,
  refreshSeq = 0,
}: {
  canEditSources: boolean;
  refreshSeq?: number;
}) {
  // ── 1. 本地显示与样式（与 DanmakuEngine 单源同步） ──
  const [dmOn, setDmOn] = useState<boolean>(() => DanmakuService.loadEnabled());
  const [style, setStyle] = useState<DanmakuStyle>(() => ({
    ...DEFAULT_DANMAKU_STYLE,
    ...DanmakuService.loadStyle(),
  }));

  // ── 2. 屏蔽规则（用户级白名单，所有账号可写） ──
  const [blockKeys, setBlockKeys] = useState<DanmakuBlockKey[]>([]);
  const [blacklistText, setBlacklistText] = useState("");
  const [filterSaving, setFilterSaving] = useState(false);

  // ── 3. 自建弹幕源 danmu_api ──
  const [danmuOn, setDanmuOn] = useState(false);
  const [danmuBase, setDanmuBase] = useState("");
  const [danmuBusy, setDanmuBusy] = useState(false);
  const [danmuMsg, setDanmuMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [diagReport, setDiagReport] = useState<DanmuDiagReport | null>(null);

  // ── 4. 弹弹play（默认关闭，需用户手动确认后开启） ──
  const [ddpOn, setDdpOn] = useState(false);
  const { askConfirmEnable, modal: confirmModal } = useSourceEnableConfirm();
  const [ddpStatus, setDdpStatus] = useState<DandanplayStatusInfo | null>(null);
  const [ddpCredOpen, setDdpCredOpen] = useState(false);
  const [ddpAppId, setDdpAppId] = useState("");
  const [ddpAppSecret, setDdpAppSecret] = useState("");
  const [ddpBusy, setDdpBusy] = useState(false);
  const [ddpMsg, setDdpMsg] = useState<{ ok: boolean; text: string } | null>(null);

  // ── 5. B 站弹幕账号 ──
  const [biliStatus, setBiliStatus] = useState<BiliCookieStatusInfo | null>(null);
  const [biliManualOpen, setBiliManualOpen] = useState(false);
  const [biliRawCookie, setBiliRawCookie] = useState("");
  const [biliBusy, setBiliBusy] = useState(false);
  const [qrState, setQrState] = useState<{
    open: boolean;
    loading: boolean;
    imgUrl: string;
    status: string;
    expired: boolean;
  }>({ open: false, loading: false, imgUrl: "", status: "", expired: false });
  const qrTimerRef = useRef<number | null>(null);
  const qrSeqRef = useRef(0);
  const mountedRef = useRef(true);

  const stopQrPoll = useCallback(() => {
    qrSeqRef.current++;
    if (qrTimerRef.current !== null) {
      window.clearTimeout(qrTimerRef.current);
      qrTimerRef.current = null;
    }
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      stopQrPoll();
    };
  }, [stopQrPoll]);

  const reloadServer = useCallback(async () => {
    const snap = await fetchDanmakuServerSnapshot();
    setBlockKeys(snap.blockKeys);
    setBlacklistText(snap.blacklistText);
    setDanmuOn(snap.danmuApiEnabled);
    setDanmuBase(snap.danmuApiBase);
    setDdpOn(snap.dandanplayEnabled);
    setDdpStatus(snap.dandanplayStatus);
    setDdpAppId(snap.dandanplayAppId);
    setBiliStatus(snap.biliStatus);
  }, []);

  useEffect(() => {
    void reloadServer();
  }, [reloadServer, refreshSeq]);

  const patchStyle = (patch: Partial<DanmakuStyle>) => {
    setStyle((prev) => {
      const next = { ...prev, ...patch };
      DanmakuService.saveStyle(next as unknown as Record<string, unknown>);
      return next;
    });
  };

  const resetStyleDefaults = () => {
    const next = { ...DEFAULT_DANMAKU_STYLE };
    DanmakuService.saveStyle(next as unknown as Record<string, unknown>);
    DanmakuService.saveEnabled(true);
    setStyle(next);
    setDmOn(true);
    showAppToast("已恢复弹幕默认显示设置");
  };

  const toggleBlockKey = async (key: DanmakuBlockKey) => {
    const next = blockKeys.includes(key)
      ? blockKeys.filter((k) => k !== key)
      : [...blockKeys, key];
    setBlockKeys(next);
    try {
      await saveDanmakuFilterSettings(next, blacklistText);
    } catch (e) {
      showAppToast(`保存屏蔽类型失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const saveBlacklist = async () => {
    setFilterSaving(true);
    try {
      await saveDanmakuFilterSettings(blockKeys, blacklistText);
      showAppToast("已保存弹幕屏蔽规则");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setFilterSaving(false);
    }
  };

  // ── 自建弹幕源操作 ──
  const doSaveDanmuApi = async (nextEnabled = danmuOn) => {
    if (!canEditSources) return;
    setDanmuBusy(true);
    setDanmuMsg(null);
    try {
      await saveDanmuApiSettings(nextEnabled, danmuBase);
      setDanmuOn(nextEnabled);
      showAppToast("已保存自建弹幕源设置");
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      setDanmuMsg({ ok: false, text: msg });
      showAppToast(`保存失败：${msg}`);
    } finally {
      setDanmuBusy(false);
    }
  };

  const onSaveDanmuApi = (nextEnabled = danmuOn, fromSwitch = false) => {
    if (!canEditSources) return;
    if (fromSwitch && nextEnabled && !danmuOn) {
      askConfirmEnable(
        "自建 / 外部 danmu_api 弹幕源",
        () => doSaveDanmuApi(true),
        "开启后将连接您填写的第三方弹幕接口拉取外部弹幕数据。",
      );
      return;
    }
    void doSaveDanmuApi(nextEnabled);
  };

  const onTestDanmuApi = async () => {
    setDanmuBusy(true);
    setDanmuMsg(null);
    setDiagReport(null);
    try {
      const r = await testDanmuApiConnection(danmuBase);
      setDanmuMsg({ ok: !!r.ok, text: r.message || (r.ok ? "连通正常" : "连通失败") });
    } catch (e) {
      setDanmuMsg({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setDanmuBusy(false);
    }
  };

  const onDiagDanmuApi = async () => {
    setDanmuBusy(true);
    setDanmuMsg(null);
    setDiagReport(null);
    try {
      const rep = await diagDanmuApiConnection(danmuBase);
      setDiagReport(rep);
    } catch (e) {
      setDanmuMsg({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setDanmuBusy(false);
    }
  };

  // ── 弹弹play 操作 ──
  const doToggleDdp = async (next: boolean) => {
    if (!canEditSources) return;
    setDdpOn(next);
    try {
      await saveDandanplayEnabled(next);
      setDdpStatus(await fetchDandanplayStatus().catch(() => ddpStatus));
    } catch (e) {
      setDdpOn(!next);
      showAppToast(`切换失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const onToggleDdp = (next: boolean) => {
    if (!canEditSources) return;
    if (next && !ddpOn) {
      askConfirmEnable(
        "弹弹play 外部弹幕源",
        () => doToggleDdp(true),
        "开启后将向第三方弹弹play 开放接口查询并加载在线弹幕。",
      );
      return;
    }
    void doToggleDdp(next);
  };

  const onTestDdp = async () => {
    setDdpBusy(true);
    setDdpMsg(null);
    try {
      const r = await testDandanplayConnection();
      if (r.ok) {
        setDdpMsg({
          ok: true,
          text: `${r.credential || "凭证"}正常，命中 ${r.hits ?? 0} 条，耗时 ${r.costMs ?? 0}ms`,
        });
      } else {
        setDdpMsg({ ok: false, text: r.error || "连接失败" });
      }
    } catch (e) {
      setDdpMsg({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setDdpBusy(false);
    }
  };

  const onSaveDdpCreds = async (clear = false) => {
    if (!canEditSources) return;
    setDdpBusy(true);
    setDdpMsg(null);
    try {
      await saveDandanplayCredentials(clear ? "" : ddpAppId, clear ? "" : ddpAppSecret);
      if (clear) {
        setDdpAppId("");
        setDdpAppSecret("");
      } else {
        setDdpAppSecret("");
      }
      setDdpStatus(await fetchDandanplayStatus().catch(() => null));
      setDdpCredOpen(false);
      showAppToast(clear ? "已恢复内置弹弹play 凭证" : "已保存自定义弹弹play 凭证");
    } catch (e) {
      showAppToast(`保存凭证失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setDdpBusy(false);
    }
  };

  // ── B 站扫码与 Cookie 操作（串行 setTimeout + mounted/seq 守卫，彻底杜绝卸载后永久 2s 轮询泄漏）──
  const startBiliQrLogin = async () => {
    stopQrPoll();
    const mySeq = qrSeqRef.current;
    setBiliManualOpen(false);
    setQrState({ open: true, loading: true, imgUrl: "", status: "正在获取二维码…", expired: false });
    try {
      const gen = await generateBiliQr();
      if (!mountedRef.current || qrSeqRef.current !== mySeq) return;
      if (!gen.ok || !gen.key || !gen.url) {
        setQrState({ open: true, loading: false, imgUrl: "", status: gen.error || "获取二维码失败", expired: true });
        return;
      }
      const dataUrl = await buildQrDataUrl(gen.url);
      if (!mountedRef.current || qrSeqRef.current !== mySeq) return;
      setQrState({ open: true, loading: false, imgUrl: dataUrl, status: "请用 B 站手机客户端扫码", expired: false });
      const qrKey = gen.key;

      const pollOnce = async () => {
        if (!mountedRef.current || qrSeqRef.current !== mySeq) return;
        try {
          const p = await pollBiliQr(qrKey);
          if (!mountedRef.current || qrSeqRef.current !== mySeq) return;
          if (p.code === 0) {
            stopQrPoll();
            setQrState({ open: false, loading: false, imgUrl: "", status: "", expired: false });
            const st = await fetchBiliStatus().catch(() => ({ exists: true }));
            if (mountedRef.current) setBiliStatus(st);
            showAppToast("B 站弹幕账号登录成功");
            return;
          }
          if (p.expired || p.code === 86038 || p.code === 86039) {
            stopQrPoll();
            setQrState((prev) => ({ ...prev, status: "二维码已过期，请刷新", expired: true }));
            return;
          }
          if (p.status) {
            setQrState((prev) => ({ ...prev, status: p.status || prev.status }));
          }
        } catch {
          /* 单次轮询抖动忽略 */
        }
        if (mountedRef.current && qrSeqRef.current === mySeq) {
          qrTimerRef.current = window.setTimeout(() => void pollOnce(), 2000);
        }
      };

      qrTimerRef.current = window.setTimeout(() => void pollOnce(), 2000);
    } catch (e) {
      if (!mountedRef.current || qrSeqRef.current !== mySeq) return;
      setQrState({
        open: true,
        loading: false,
        imgUrl: "",
        status: e instanceof Error ? e.message : String(e),
        expired: true,
      });
    }
  };

  const onSaveBiliCookie = async () => {
    if (!biliRawCookie.trim()) {
      showAppToast("请先粘贴有效的 Cookie 内容");
      return;
    }
    setBiliBusy(true);
    try {
      const r = await saveBiliManualCookie(biliRawCookie);
      setBiliRawCookie("");
      setBiliManualOpen(false);
      setBiliStatus({ exists: true, uid: r.uid });
      showAppToast(r.uid ? `已保存 B 站 Cookie (UID ${r.uid})` : "已保存 B 站 Cookie");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBiliBusy(false);
    }
  };

  const onClearBili = async () => {
    setBiliBusy(true);
    try {
      await clearBiliCookie();
      setBiliStatus({ exists: false });
      showAppToast("已清除 B 站弹幕 Cookie");
    } catch (e) {
      showAppToast(`清除失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setBiliBusy(false);
    }
  };

  const ddpCredLabel =
    ddpStatus?.credential === "custom"
      ? `自定义凭证${ddpStatus.appId ? ` (${maskAppId(ddpStatus.appId)})` : ""}`
      : ddpStatus?.credential === "builtin"
        ? "内置凭证就绪"
        : "未配置凭证";

  return (
    <div className="spg-section">
      {/* ── 分组 1：显示与样式 ── */}
      <SettingsGroup
        title="显示与样式"
        action={
          <button type="button" className="spg-link-btn" onClick={resetStyleDefaults}>
            <IcoReset size={13} />
            恢复默认
          </button>
        }
      >
        <SettingsRow
          label="默认开启弹幕"
          control={
            <SettingsSwitch
              ariaLabel="默认开启弹幕"
              checked={dmOn}
              onChange={(v) => {
                DanmakuService.saveEnabled(v);
                setDmOn(v);
              }}
            />
          }
        />
        <SettingsRow
          label="字体大小"
          stack
          control={
            <SettingsSlider
              ariaLabel="弹幕字体大小"
              value={Math.round((style.fontScale / DEFAULT_DANMAKU_STYLE.fontScale) * 100)}
              min={65}
              max={150}
              step={5}
              defaultValue={100}
              format={(v) => `${v}%`}
              onChange={(pct) =>
                patchStyle({
                  fontScale: Number(((pct / 100) * DEFAULT_DANMAKU_STYLE.fontScale).toFixed(4)),
                })
              }
            />
          }
        />
        <SettingsRow
          label="不透明度"
          stack
          control={
            <SettingsSlider
              ariaLabel="弹幕不透明度"
              value={Math.round(style.opacity * 100)}
              min={30}
              max={100}
              step={5}
              defaultValue={Math.round(DEFAULT_DANMAKU_STYLE.opacity * 100)}
              format={(v) => `${v}%`}
              onChange={(pct) => patchStyle({ opacity: Number((pct / 100).toFixed(2)) })}
            />
          }
        />
        <SettingsRow
          label="滚动速度"
          control={
            <SettingsSegmented
              ariaLabel="弹幕滚动速度"
              compact
              value={nearestSpeedKey(style.scrollDuration)}
              options={SPEED_OPTIONS}
              onChange={(v) => patchStyle({ scrollDuration: Number(v) })}
            />
          }
        />
        <SettingsRow
          label="显示区域"
          stack
          control={
            <SettingsSegmented
              ariaLabel="弹幕显示区域"
              compact
              value={nearestAreaKey(style.displayArea)}
              options={AREA_OPTIONS}
              onChange={(v) => patchStyle({ displayArea: Number(v) })}
            />
          }
        />
        <SettingsRow
          label="字体加粗"
          control={
            <SettingsSwitch
              ariaLabel="弹幕字体加粗"
              checked={!!style.bold}
              onChange={(v) => patchStyle({ bold: v })}
            />
          }
        />
        <SettingsRow
          label="密度自适应缩放"
          control={
            <SettingsSwitch
              ariaLabel="弹幕密度自适应缩放"
              checked={!!style.autoScale}
              onChange={(v) => patchStyle({ autoScale: v })}
            />
          }
        />
      </SettingsGroup>

      {/* ── 分组 2：屏蔽规则（多用户独立保存，即时生效） ── */}
      <SettingsGroup title="屏蔽规则">
        <SettingsRow
          label="屏蔽类型"
          stack
          control={
            <div className="spg-chip-group" role="group" aria-label="弹幕屏蔽类型">
              {DANMAKU_BLOCK_OPTIONS.map((opt) => {
                const on = blockKeys.includes(opt.key);
                return (
                  <button
                    key={opt.key}
                    type="button"
                    aria-pressed={on}
                    className={`spg-chip${on ? " on" : ""}`}
                    onClick={() => void toggleBlockKey(opt.key)}
                  >
                    {on && <IcoCheck size={12} strokeWidth={2.5} aria-hidden="true" />}
                    <span>{opt.label}</span>
                  </button>
                );
              })}
            </div>
          }
        />
        <div className="spg-row is-block">
          <div className="spg-block-head">
            <span className="spg-row-label">屏蔽关键词</span>
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={filterSaving}
              onClick={() => void saveBlacklist()}
            >
              {filterSaving ? "保存中…" : "保存规则"}
            </button>
          </div>
          <textarea
            className="spg-textarea"
            rows={3}
            value={blacklistText}
            placeholder="每行输入一个屏蔽词，匹配时忽略大小写"
            onChange={(e) => setBlacklistText(e.target.value)}
          />
        </div>
      </SettingsGroup>

      {/* ── 分组 3：弹幕源配置（自建 danmu_api / 弹弹play / B站） ── */}
      <SettingsGroup title="弹幕源">
        {/* 自建弹幕源 danmu_api */}
        <SettingsRow
          label="自建弹幕源"
          control={
            canEditSources ? (
              <SettingsSwitch
                ariaLabel="启用自建弹幕源"
                checked={danmuOn}
                disabled={danmuBusy}
                onChange={(v) => onSaveDanmuApi(v, true)}
              />
            ) : (
              <span className="spg-status-pill">
                <i className={`spg-dot${danmuOn ? " ok" : ""}`} />
                {danmuOn ? "已启用" : "未启用"}
              </span>
            )
          }
        />
        {canEditSources && (
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <input
                type="url"
                className="spg-input"
                value={danmuBase}
                placeholder="http://192.168.1.10:9321 或含路径 Token 的接口基址"
                onChange={(e) => setDanmuBase(e.target.value)}
              />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={danmuBusy}
                onClick={() => void onSaveDanmuApi(danmuOn)}
              >
                保存
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={danmuBusy || !danmuBase.trim()}
                onClick={() => void onTestDanmuApi()}
              >
                测试
              </button>
              <button
                type="button"
                className="spg-btn"
                disabled={danmuBusy || !danmuBase.trim()}
                onClick={() => void onDiagDanmuApi()}
              >
                <IcoDiag size={13} />
                诊断
              </button>
            </div>
            {danmuMsg && (
              <div className={`spg-feedback${danmuMsg.ok ? " ok" : " err"}`}>{danmuMsg.text}</div>
            )}
            {diagReport && (
              <div className="spg-diag-list">
                {diagReport.summary && (
                  <div className={`spg-feedback${diagReport.ok ? " ok" : " err"}`}>{diagReport.summary}</div>
                )}
                {diagReport.steps?.map((st) => (
                  <div className="spg-diag-item" key={st.id}>
                    <span className="spg-diag-name">
                      <i className={`spg-dot${st.state === "ok" ? " ok" : st.state === "fail" ? " err" : ""}`} />
                      {st.label}
                    </span>
                    <span className="spg-diag-detail">{st.detail}</span>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}

        {/* 弹弹play 开放接口 */}
        <SettingsRow
          label="弹弹play"
          stack
          control={
            <div className="spg-inline-group">
              <span className="spg-status-pill">
                <i className={`spg-dot${ddpStatus?.configured && ddpOn ? " ok" : ""}`} />
                {ddpCredLabel}
              </span>
              {canEditSources && (
                <>
                  <SettingsSwitch
                    ariaLabel="启用弹弹play 弹幕源"
                    checked={ddpOn}
                    disabled={ddpBusy}
                    onChange={(v) => void onToggleDdp(v)}
                  />
                  <button
                    type="button"
                    className="spg-btn"
                    disabled={ddpBusy || !ddpOn}
                    onClick={() => void onTestDdp()}
                  >
                    测试
                  </button>
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => setDdpCredOpen((v) => !v)}
                  >
                    <IcoKey size={13} />
                    凭证
                  </button>
                </>
              )}
            </div>
          }
        />
        {ddpMsg && (
          <div className="spg-row is-block">
            <div className={`spg-feedback${ddpMsg.ok ? " ok" : " err"}`}>{ddpMsg.text}</div>
          </div>
        )}
        {canEditSources && ddpCredOpen && (
          <div className="spg-row is-block">
            <div className="spg-subpanel">
              <div className="spg-input-row">
                <input
                  type="text"
                  className="spg-input"
                  value={ddpAppId}
                  placeholder="自定义 AppId（留空还原内置）"
                  onChange={(e) => setDdpAppId(e.target.value)}
                />
                <input
                  type="password"
                  className="spg-input"
                  value={ddpAppSecret}
                  placeholder="自定义 AppSecret"
                  onChange={(e) => setDdpAppSecret(e.target.value)}
                />
              </div>
              <div className="spg-inline-group">
                <button
                  type="button"
                  className="spg-btn is-primary"
                  disabled={ddpBusy}
                  onClick={() => void onSaveDdpCreds(false)}
                >
                  保存凭证
                </button>
                <button
                  type="button"
                  className="spg-btn"
                  disabled={ddpBusy}
                  onClick={() => void onSaveDdpCreds(true)}
                >
                  还原内置
                </button>
              </div>
            </div>
          </div>
        )}

        {/* B 站弹幕账号 */}
        <SettingsRow
          label="B 站弹幕"
          stack
          control={
            <div className="spg-inline-group">
              <span className="spg-status-pill">
                <i className={`spg-dot${biliStatus?.exists ? " ok" : ""}`} />
                {biliStatus?.exists
                  ? biliStatus.uid
                    ? `已登录 (UID ${biliStatus.uid})`
                    : "已配置 Cookie"
                  : "未登录"}
              </span>
              {canEditSources && (
                <>
                  <button type="button" className="spg-btn is-primary" onClick={() => void startBiliQrLogin()}>
                    <IcoQr size={13} />
                    扫码登录
                  </button>
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => {
                      stopQrPoll();
                      setQrState({ open: false, loading: false, imgUrl: "", status: "", expired: false });
                      setBiliManualOpen((v) => !v);
                    }}
                  >
                    手动 Cookie
                  </button>
                  {biliStatus?.exists && (
                    <button
                      type="button"
                      className="spg-btn is-danger"
                      disabled={biliBusy}
                      onClick={() => void onClearBili()}
                    >
                      清除
                    </button>
                  )}
                </>
              )}
            </div>
          }
        />

        {canEditSources && qrState.open && (
          <div className="spg-row is-block">
            <div className="spg-qr-box">
              {qrState.imgUrl ? (
                <img className="spg-qr-img" src={qrState.imgUrl} alt="B 站登录二维码" />
              ) : (
                <div className="spg-qr-ph">{qrState.loading ? "加载中…" : "无二维码"}</div>
              )}
              <div className="spg-qr-side">
                <div className="spg-val-text">{qrState.status}</div>
                <div className="spg-inline-group">
                  {qrState.expired && (
                    <button type="button" className="spg-btn is-primary" onClick={() => void startBiliQrLogin()}>
                      刷新二维码
                    </button>
                  )}
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => {
                      stopQrPoll();
                      setQrState({ open: false, loading: false, imgUrl: "", status: "", expired: false });
                    }}
                  >
                    取消
                  </button>
                </div>
              </div>
            </div>
          </div>
        )}

        {canEditSources && biliManualOpen && (
          <div className="spg-row is-block">
            <div className="spg-subpanel">
              <textarea
                className="spg-textarea"
                rows={2}
                value={biliRawCookie}
                placeholder="粘贴含 SESSDATA / DedeUserID 的完整 Cookie 字符串"
                onChange={(e) => setBiliRawCookie(e.target.value)}
              />
              <div className="spg-inline-group">
                <button
                  type="button"
                  className="spg-btn is-primary"
                  disabled={biliBusy}
                  onClick={() => void onSaveBiliCookie()}
                >
                  保存 Cookie
                </button>
                <button type="button" className="spg-btn" onClick={() => setBiliManualOpen(false)}>
                  取消
                </button>
              </div>
            </div>
          </div>
        )}
      </SettingsGroup>
      {confirmModal}
    </div>
  );
}
