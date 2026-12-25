// components/settings/danmuEngine/EngineConfigTab.tsx —— 内置多平台弹幕引擎全量参数配置页。
// 覆盖 6 大分类全部配置项，支持全局检索、可视化源排序/合并组、B站扫码与检测、
// AI/NipaPlay 连通测试、远程映射刷新、缓存精细清理、JSON 导入导出与一键批量热生效。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  Check as IcoCheck,
  Download as IcoDownload,
  Eye as IcoEye,
  EyeOff as IcoEyeOff,
  Info as IcoInfo,
  QrCode as IcoQr,
  RefreshCw as IcoRefresh,
  RotateCcw as IcoReset,
  Search as IcoSearch,
  Sparkles as IcoSparkles,
  Trash2 as IcoTrash,
  Upload as IcoUpload,
  X as IcoX,
} from "@/components/icons";
import {
  buildExportConfigPayload,
  checkEngineBiliQr,
  fetchEngineBiliCookieStatus,
  generateEngineBiliQr,
  parseImportConfigJson,
  refreshEngineAutoMatchMapping,
  refreshEngineTitleMapping,
  saveEngineBiliCookie,
  saveEngineEnvBatch,
  verifyEngineAi,
  verifyEngineBiliCookie,
  verifyEngineNipaplay,
} from "../../../lib/builtinDanmu/api";
import {
  ASS_FONT_PRESETS,
  ENV_CATEGORY_META,
  ENV_CATEGORY_ORDER,
  ENV_FIELD_LABELS,
  ENV_GROUP_DEFS,
  ENV_OPTION_LABELS,
  FALLBACK_ENV_META,
  GRADIENT_PRESETS,
  HIDDEN_ENV_KEYS,
  MULTILINE_ENV_KEYS,
} from "../../../lib/builtinDanmu/catalog";
import type {
  BiliCookieStatusResult,
  DanmuEngineConfigResponse,
  EnvCategoryKey,
  EnvVarMeta,
} from "../../../lib/builtinDanmu/types";
import { buildQrDataUrl } from "../../../lib/danmakuConfigApi";
import { showAppToast } from "../../../lib/metaApply";
import {
  SettingsGroup,
  SettingsRow,
  SettingsSegmented,
  SettingsSwitch,
} from "../SettingsControls";
import { CacheClearModal } from "./CacheClearModal";
import {
  MergePairsEditor,
  PlatformOrderEditor,
  SourceOrderEditor,
} from "./SourceOrderEditor";

interface ResolvedField {
  key: string;
  label: string;
  category: EnvCategoryKey;
  groupName: string;
  meta: EnvVarMeta;
  effectiveDisplay: string;
}

function formatEffectiveValue(val: unknown): string {
  if (val === null || val === undefined) return "";
  if (Array.isArray(val)) return val.join(",");
  if (typeof val === "object") {
    try {
      return JSON.stringify(val);
    } catch {
      return String(val);
    }
  }
  return String(val);
}

function isTruthyString(v: string): boolean {
  const s = v.trim().toLowerCase();
  return s === "true" || s === "1" || s === "yes";
}

export function EngineConfigTab({
  canEdit,
  running,
  liveConfig,
  envFileValues,
  onReload,
}: {
  canEdit: boolean;
  running: boolean;
  liveConfig: DanmuEngineConfigResponse | null;
  envFileValues: Record<string, string>;
  onReload: () => Promise<void>;
}) {
  const [activeCategory, setActiveCategory] = useState<EnvCategoryKey | "all">("source");
  const [searchQuery, setSearchQuery] = useState("");
  const [draft, setDraft] = useState<Record<string, string>>({});
  const [deletedKeys, setDeletedKeys] = useState<Set<string>>(() => new Set());
  const [revealedKeys, setRevealedKeys] = useState<Record<string, boolean>>({});
  const [expandedInfoKeys, setExpandedInfoKeys] = useState<Record<string, boolean>>({});
  const [saving, setSaving] = useState(false);
  const [cacheModalOpen, setCacheModalOpen] = useState(false);

  // 专项工具状态：B站扫码/检测、AI 连通性、NipaPlay 连通性、远程映射刷新
  const [biliCheck, setBiliCheck] = useState<BiliCookieStatusResult | null>(null);
  const [biliBusy, setBiliBusy] = useState(false);
  const [qrState, setQrState] = useState<{
    open: boolean;
    loading: boolean;
    imgUrl: string;
    status: string;
    expired: boolean;
  }>({ open: false, loading: false, imgUrl: "", status: "", expired: false });
  const qrTimerRef = useRef<number | null>(null);

  const [aiVerifyMsg, setAiVerifyMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [aiBusy, setAiBusy] = useState(false);
  const [ddpVerifyMsg, setDdpVerifyMsg] = useState<{ ok: boolean; text: string } | null>(null);
  const [ddpBusy, setDdpBusy] = useState(false);
  const [mappingBusy, setMappingBusy] = useState<string | null>(null);

  const importInputRef = useRef<HTMLInputElement | null>(null);

  const stopQrPoll = useCallback(() => {
    if (qrTimerRef.current !== null) {
      window.clearInterval(qrTimerRef.current);
      qrTimerRef.current = null;
    }
  }, []);

  useEffect(() => () => stopQrPoll(), [stopQrPoll]);

  // 基准配置值：运行中优先 originalEnvVars，离线用持久化 .env
  const baseValues = useMemo<Record<string, string>>(() => {
    const merged: Record<string, string> = { ...envFileValues };
    if (liveConfig?.originalEnvVars) {
      for (const [k, v] of Object.entries(liveConfig.originalEnvVars)) {
        if (typeof v === "string") merged[k] = v;
      }
    }
    return merged;
  }, [envFileValues, liveConfig]);

  // 解析完整字段清单（合并服务端实时 envVarConfig 与本地兜底 Schema）
  const allFields = useMemo<ResolvedField[]>(() => {
    const schema: Record<string, EnvVarMeta> = {
      ...FALLBACK_ENV_META,
      ...(liveConfig?.envVarConfig ?? {}),
    };
    const keySet = new Set<string>([
      ...Object.keys(schema),
      ...Object.keys(baseValues),
    ]);

    const groupLookup = new Map<string, { cat: EnvCategoryKey; group: string; order: number }>();
    let seq = 0;
    for (const cat of ENV_CATEGORY_ORDER) {
      for (const grp of ENV_GROUP_DEFS[cat]) {
        for (const k of grp.keys) {
          groupLookup.set(k, { cat, group: grp.name, order: ++seq });
        }
      }
    }

    const list: (ResolvedField & { _order: number })[] = [];
    for (const key of keySet) {
      if (HIDDEN_ENV_KEYS.has(key)) continue;
      if (
        key === "localCacheValid" ||
        key === "redisValid" ||
        key === "localRedisValid" ||
        key === "aiValid"
      ) {
        continue;
      }
      const meta: EnvVarMeta = schema[key] ?? {
        category: "system",
        type: "text",
        description: "",
      };
      const mapped = groupLookup.get(key);
      const category: EnvCategoryKey = mapped?.cat ?? meta.category ?? "system";
      const groupName = mapped?.group ?? "其他配置";
      const eff = liveConfig?.envs ? liveConfig.envs[key] : baseValues[key];
      list.push({
        key,
        label: ENV_FIELD_LABELS[key] || key,
        category,
        groupName,
        meta,
        effectiveDisplay: formatEffectiveValue(eff),
        _order: mapped?.order ?? 99999,
      });
    }

    list.sort((a, b) => a._order - b._order || a.key.localeCompare(b.key));
    return list;
  }, [liveConfig, baseValues]);

  const categoryCounts = useMemo(() => {
    const counts: Record<string, number> = { all: allFields.length };
    for (const cat of ENV_CATEGORY_ORDER) counts[cat] = 0;
    for (const f of allFields) counts[f.category] = (counts[f.category] || 0) + 1;
    return counts;
  }, [allFields]);

  const getFieldValue = useCallback(
    (field: ResolvedField): string => {
      if (deletedKeys.has(field.key)) return "";
      if (Object.prototype.hasOwnProperty.call(draft, field.key)) return draft[field.key];
      if (Object.prototype.hasOwnProperty.call(baseValues, field.key) && baseValues[field.key] !== "") {
        return baseValues[field.key];
      }
      // 布尔/下拉若 .env 中未显式设置，则回显当前运行态默认值
      if (
        (field.meta.type === "boolean" || field.meta.type === "select") &&
        field.effectiveDisplay !== ""
      ) {
        return field.effectiveDisplay;
      }
      return baseValues[field.key] ?? "";
    },
    [draft, deletedKeys, baseValues],
  );

  const updateField = (key: string, nextVal: string) => {
    if (!canEdit) return;
    setDeletedKeys((prev) => {
      if (!prev.has(key)) return prev;
      const n = new Set(prev);
      n.delete(key);
      return n;
    });
    setDraft((prev) => {
      const orig = baseValues[key] ?? "";
      if (nextVal === orig) {
        const copy = { ...prev };
        delete copy[key];
        return copy;
      }
      return { ...prev, [key]: nextVal };
    });
  };

  const resetFieldToDefault = (key: string) => {
    if (!canEdit) return;
    setDraft((prev) => {
      const copy = { ...prev };
      delete copy[key];
      return copy;
    });
    setDeletedKeys((prev) => {
      const n = new Set(prev);
      n.add(key);
      return n;
    });
  };

  const dirtyCount = Object.keys(draft).length + deletedKeys.size;

  const discardChanges = () => {
    setDraft({});
    setDeletedKeys(new Set());
  };

  const handleSaveAll = async () => {
    if (!canEdit || saving || dirtyCount === 0) return;
    setSaving(true);
    try {
      await saveEngineEnvBatch({
        set: draft,
        delete: [...deletedKeys],
      });
      setDraft({});
      setDeletedKeys(new Set());
      // Go 后端已在返回前同步触发运行中引擎的 /api/env/set|del 即时热重载，短暂缓冲后拉最新快照
      await new Promise((r) => window.setTimeout(r, 120));
      await onReload();
      showAppToast(running ? "配置已保存并热生效" : "配置已保存至持久化文件");
    } catch (e) {
      showAppToast(`保存失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
    }
  };

  const handleExport = () => {
    const merged = { ...baseValues, ...draft };
    for (const k of deletedKeys) delete merged[k];
    const hasMasked = Object.entries(merged).some(
      ([k, v]) => k !== "ADMIN_TOKEN" && typeof v === "string" && /^\*+$/.test(v),
    );
    if (hasMasked) {
      showAppToast("当前仅具备只读脱敏视图，无法导出完整配置");
      return;
    }
    const payload = buildExportConfigPayload(merged);
    const blob = new Blob([JSON.stringify(payload, null, 2)], {
      type: "application/json;charset=utf-8",
    });
    const url = URL.createObjectURL(blob);
    const a = document.createElement("a");
    a.href = url;
    a.download = `anibox-danmu-engine-${new Date().toISOString().slice(0, 10)}.json`;
    document.body.appendChild(a);
    a.click();
    a.remove();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    showAppToast(`已导出 ${Object.keys(payload.values).length} 项配置`);
  };

  const handleImportFile = async (file: File | undefined) => {
    if (!file || !canEdit) return;
    try {
      const text = await file.text();
      const { entries, skippedMasked } = parseImportConfigJson(text);
      setSaving(true);
      await saveEngineEnvBatch({ set: entries });
      setDraft({});
      setDeletedKeys(new Set());
      await new Promise((r) => window.setTimeout(r, 120));
      await onReload();
      const suffix =
        skippedMasked.length > 0 ? `（跳过 ${skippedMasked.length} 项脱敏值）` : "";
      showAppToast(`已导入 ${Object.keys(entries).length} 项配置${suffix}`);
    } catch (e) {
      showAppToast(`导入失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setSaving(false);
      if (importInputRef.current) importInputRef.current.value = "";
    }
  };

  // ── B 站 Cookie 检测与扫码登录 ──
  const handleVerifyBili = async () => {
    if (!running || biliBusy) return;
    setBiliBusy(true);
    try {
      const pending = draft.BILIBILI_COOKIE;
      const res = pending
        ? await verifyEngineBiliCookie(pending)
        : await fetchEngineBiliCookieStatus();
      setBiliCheck(res);
    } catch (e) {
      setBiliCheck({
        isValid: false,
        error: e instanceof Error ? e.message : String(e),
      });
    } finally {
      setBiliBusy(false);
    }
  };

  const startBiliQr = async () => {
    if (!running || !canEdit) return;
    stopQrPoll();
    setQrState({
      open: true,
      loading: true,
      imgUrl: "",
      status: "正在生成二维码…",
      expired: false,
    });
    try {
      const gen = await generateEngineBiliQr();
      const dataUrl = await buildQrDataUrl(gen.url);
      setQrState({
        open: true,
        loading: false,
        imgUrl: dataUrl,
        status: "请使用 B 站手机客户端扫码确认",
        expired: false,
      });
      const key = gen.qrcode_key;
      qrTimerRef.current = window.setInterval(async () => {
        try {
          const st = await checkEngineBiliQr(key);
          if (st.code === 0 && st.cookie) {
            stopQrPoll();
            setQrState((prev) => ({ ...prev, status: "登录成功，正在保存 Cookie…" }));
            const saved = await saveEngineBiliCookie(st.cookie);
            setQrState({
              open: false,
              loading: false,
              imgUrl: "",
              status: "",
              expired: false,
            });
            setDraft((prev) => {
              const copy = { ...prev };
              delete copy.BILIBILI_COOKIE;
              return copy;
            });
            setBiliCheck({ isValid: true, uname: saved.uname });
            await onReload();
            showAppToast(
              saved.uname ? `B 站登录成功（${saved.uname}）` : "B 站 Cookie 已保存",
            );
          } else if (st.code === 86038) {
            stopQrPoll();
            setQrState((prev) => ({ ...prev, status: "二维码已过期，请重新获取", expired: true }));
          } else if (st.code === 86090) {
            setQrState((prev) => ({ ...prev, status: "已扫码，请在手机上点击确认" }));
          }
        } catch {
          /* 单次轮询抖动忽略 */
        }
      }, 2200);
    } catch (e) {
      setQrState({
        open: true,
        loading: false,
        imgUrl: "",
        status: e instanceof Error ? e.message : String(e),
        expired: true,
      });
    }
  };

  // ── AI / NipaPlay / 远程映射验证 ──
  const handleVerifyAi = async () => {
    if (!running || aiBusy) return;
    setAiBusy(true);
    setAiVerifyMsg(null);
    try {
      const res = await verifyEngineAi({
        aiBaseUrl: draft.AI_BASE_URL ?? baseValues.AI_BASE_URL,
        aiModel: draft.AI_MODEL ?? baseValues.AI_MODEL,
        aiApiKey: draft.AI_API_KEY ?? baseValues.AI_API_KEY,
      });
      setAiVerifyMsg({ ok: res.ok, text: res.message });
    } catch (e) {
      setAiVerifyMsg({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setAiBusy(false);
    }
  };

  const handleVerifyNipaplay = async () => {
    if (!running || ddpBusy) return;
    setDdpBusy(true);
    setDdpVerifyMsg(null);
    try {
      const res = await verifyEngineNipaplay({
        dandanplayAccount: draft.DANDANPLAY_ACCOUNT ?? baseValues.DANDANPLAY_ACCOUNT,
        dandanplayPassword: draft.DANDANPLAY_PASSWORD ?? baseValues.DANDANPLAY_PASSWORD,
      });
      setDdpVerifyMsg({ ok: res.ok, text: res.message });
    } catch (e) {
      setDdpVerifyMsg({ ok: false, text: e instanceof Error ? e.message : String(e) });
    } finally {
      setDdpBusy(false);
    }
  };

  const handleRefreshMapping = async (kind: "title" | "auto") => {
    if (!running || mappingBusy) return;
    setMappingBusy(kind);
    try {
      const res =
        kind === "title"
          ? await refreshEngineTitleMapping()
          : await refreshEngineAutoMatchMapping();
      showAppToast(res.message);
    } catch (e) {
      showAppToast(`刷新失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setMappingBusy(null);
    }
  };

  // 过滤并按分组整理当前视图字段
  const groupedSections = useMemo(() => {
    const q = searchQuery.trim().toLowerCase();
    const filtered = allFields.filter((f) => {
      if (!q && activeCategory !== "all" && f.category !== activeCategory) return false;
      if (!q) return true;
      const val = getFieldValue(f);
      const hay = [
        f.key,
        f.label,
        f.groupName,
        ENV_CATEGORY_META[f.category].label,
        f.meta.description || "",
        val,
      ]
        .join(" ")
        .toLowerCase();
      return hay.includes(q);
    });

    const groups: { id: string; title: string; category: EnvCategoryKey; items: ResolvedField[] }[] =
      [];
    const idxMap = new Map<string, number>();
    for (const f of filtered) {
      const id = `${f.category}::${f.groupName}`;
      if (!idxMap.has(id)) {
        idxMap.set(id, groups.length);
        groups.push({ id, title: f.groupName, category: f.category, items: [] });
      }
      groups[idxMap.get(id)!].items.push(f);
    }
    return groups;
  }, [allFields, activeCategory, searchQuery, getFieldValue]);

  const renderGroupAction = (groupTitle: string) => {
    if (!running || !canEdit) return undefined;
    if (groupTitle === "AI 辅助匹配") {
      return (
        <button
          type="button"
          className="spg-btn"
          disabled={aiBusy}
          onClick={() => void handleVerifyAi()}
        >
          <IcoSparkles size={13} />
          <span>{aiBusy ? "测试中…" : "测试 AI 连通性"}</span>
        </button>
      );
    }
    if (groupTitle === "NipaPlay 中转弹弹play") {
      return (
        <button
          type="button"
          className="spg-btn"
          disabled={ddpBusy}
          onClick={() => void handleVerifyNipaplay()}
        >
          <IcoRefresh size={13} />
          <span>{ddpBusy ? "验证中…" : "测试账号连通性"}</span>
        </button>
      );
    }
    return undefined;
  };

  const renderField = (field: ResolvedField) => {
    const val = getFieldValue(field);
    const isDirty =
      Object.prototype.hasOwnProperty.call(draft, field.key) || deletedKeys.has(field.key);
    const isSensitive = !!field.meta.sensitive;
    const isRevealed = !!revealedKeys[field.key];
    const hasDesc = Boolean(field.meta.description?.trim());
    const infoOpen = !!expandedInfoKeys[field.key];
    const optLabels = ENV_OPTION_LABELS[field.key] ?? {};

    const labelNode = (
      <div className="dme-field-title-wrap">
        <span className="dme-field-title">{field.label}</span>
        <span className="dme-env-tag">{field.key}</span>
        {isDirty && <span className="dme-dirty-dot" title="待保存" />}
        {hasDesc && (
          <button
            type="button"
            className={`dme-icon-tiny${infoOpen ? " is-active" : ""}`}
            title="查看说明"
            aria-label={`查看 ${field.label} 说明`}
            aria-expanded={infoOpen}
            onClick={() =>
              setExpandedInfoKeys((prev) => ({ ...prev, [field.key]: !prev[field.key] }))
            }
          >
            <IcoInfo size={13} />
          </button>
        )}
        {canEdit && (val !== "" || isDirty) && field.key !== "TOKEN" && (
          <button
            type="button"
            className="dme-icon-tiny"
            title="恢复默认"
            aria-label={`恢复 ${field.label} 默认值`}
            onClick={() => resetFieldToDefault(field.key)}
          >
            <IcoReset size={12} />
          </button>
        )}
      </div>
    );

    const descBlock =
      infoOpen && hasDesc ? (
        <div className="dme-field-desc">{field.meta.description}</div>
      ) : null;

    // 1. 专属可视化控件：数据源顺序 / 多源合并 / 优选平台
    if (field.key === "SOURCE_ORDER") {
      return (
        <div className="spg-row is-block" key={field.key}>
          {labelNode}
          {descBlock}
          <SourceOrderEditor
            value={val}
            disabled={!canEdit}
            onChange={(v) => updateField(field.key, v)}
          />
        </div>
      );
    }
    if (field.key === "MERGE_SOURCE_PAIRS") {
      return (
        <div className="spg-row is-block" key={field.key}>
          {labelNode}
          {descBlock}
          <MergePairsEditor
            value={val}
            disabled={!canEdit}
            onChange={(v) => updateField(field.key, v)}
          />
        </div>
      );
    }
    if (field.key === "PLATFORM_ORDER") {
      return (
        <div className="spg-row is-block" key={field.key}>
          {labelNode}
          {descBlock}
          <PlatformOrderEditor
            value={val}
            disabled={!canEdit}
            onChange={(v) => updateField(field.key, v)}
          />
        </div>
      );
    }

    // 2. B 站 Cookie 专属块（内嵌扫码 + 检测 + 输入）
    if (field.key === "BILIBILI_COOKIE") {
      return (
        <div className="spg-row is-block" key={field.key}>
          <div className="spg-block-head">
            {labelNode}
            <div className="spg-inline-group">
              {running && (
                <button
                  type="button"
                  className="spg-btn"
                  disabled={biliBusy}
                  onClick={() => void handleVerifyBili()}
                >
                  {biliBusy ? "检测中…" : "检测有效性"}
                </button>
              )}
              {running && canEdit && (
                <button
                  type="button"
                  className="spg-btn is-primary"
                  onClick={() => void startBiliQr()}
                >
                  <IcoQr size={13} />
                  <span>扫码登录</span>
                </button>
              )}
            </div>
          </div>
          {descBlock}
          <div className="spg-input-row">
            <input
              type={isRevealed ? "text" : "password"}
              className="spg-input"
              value={val}
              disabled={!canEdit}
              placeholder="粘贴包含 SESSDATA 与 bili_jct 的完整 Cookie，或点击右侧扫码登录"
              onChange={(e) => updateField(field.key, e.target.value)}
            />
            <button
              type="button"
              className="spg-btn"
              onClick={() =>
                setRevealedKeys((prev) => ({ ...prev, [field.key]: !prev[field.key] }))
              }
              aria-label={isRevealed ? "隐藏" : "显示"}
            >
              {isRevealed ? <IcoEyeOff size={14} /> : <IcoEye size={14} />}
            </button>
          </div>
          {biliCheck && (
            <div className={`spg-feedback${biliCheck.isValid ? " ok" : " err"}`}>
              {biliCheck.isValid
                ? `Cookie 有效${biliCheck.uname ? `，当前账号 ${biliCheck.uname}` : ""}${
                    biliCheck.expiresAt
                      ? `，预计有效期至 ${new Date(biliCheck.expiresAt * 1000).toLocaleDateString("zh-CN")}`
                      : ""
                  }`
                : biliCheck.error || "Cookie 无效或未配置"}
            </div>
          )}
          {qrState.open && (
            <div className="spg-qr-box">
              {qrState.imgUrl ? (
                <img className="spg-qr-img" src={qrState.imgUrl} alt="B 站扫码登录二维码" />
              ) : (
                <div className="spg-qr-ph">{qrState.loading ? "加载中…" : "无二维码"}</div>
              )}
              <div className="spg-qr-side">
                <div className="spg-val-text">{qrState.status}</div>
                <div className="spg-inline-group">
                  {qrState.expired && (
                    <button
                      type="button"
                      className="spg-btn is-primary"
                      onClick={() => void startBiliQr()}
                    >
                      刷新二维码
                    </button>
                  )}
                  <button
                    type="button"
                    className="spg-btn"
                    onClick={() => {
                      stopQrPoll();
                      setQrState({
                        open: false,
                        loading: false,
                        imgUrl: "",
                        status: "",
                        expired: false,
                      });
                    }}
                  >
                    取消
                  </button>
                </div>
              </div>
            </div>
          )}
        </div>
      );
    }

    // 3. 布尔开关
    if (field.meta.type === "boolean") {
      return (
        <div className="dme-row-wrap" key={field.key}>
          <SettingsRow
            label={field.label}
            value={
              <span className="dme-inline-meta">
                <span className="dme-env-tag">{field.key}</span>
                {isDirty && <span className="dme-dirty-dot" />}
                {hasDesc && (
                  <button
                    type="button"
                    className={`dme-icon-tiny${infoOpen ? " is-active" : ""}`}
                    aria-label="查看说明"
                    onClick={() =>
                      setExpandedInfoKeys((p) => ({ ...p, [field.key]: !p[field.key] }))
                    }
                  >
                    <IcoInfo size={13} />
                  </button>
                )}
              </span>
            }
            control={
              <SettingsSwitch
                ariaLabel={field.label}
                checked={isTruthyString(val)}
                disabled={!canEdit}
                onChange={(next) => updateField(field.key, next ? "true" : "false")}
              />
            }
          />
          {infoOpen && hasDesc && <div className="dme-row-desc">{field.meta.description}</div>}
        </div>
      );
    }

    // 4. 枚举选择（2–4 项走 Apple 分段胶囊，多于 4 项走下拉框）
    if (field.meta.type === "select" && field.meta.options && field.meta.options.length > 0) {
      const opts = field.meta.options;
      const curVal = opts.includes(val) ? val : opts[0];
      if (opts.length <= 4) {
        return (
          <div className="dme-row-wrap" key={field.key}>
            <SettingsRow
              label={field.label}
              stack
              value={
                <span className="dme-inline-meta">
                  <span className="dme-env-tag">{field.key}</span>
                  {isDirty && <span className="dme-dirty-dot" />}
                  {hasDesc && (
                    <button
                      type="button"
                      className={`dme-icon-tiny${infoOpen ? " is-active" : ""}`}
                      aria-label="查看说明"
                      onClick={() =>
                        setExpandedInfoKeys((p) => ({ ...p, [field.key]: !p[field.key] }))
                      }
                    >
                      <IcoInfo size={13} />
                    </button>
                  )}
                </span>
              }
              control={
                <SettingsSegmented
                  ariaLabel={field.label}
                  compact
                  value={curVal}
                  options={opts.map((o) => ({ value: o, label: optLabels[o] || o }))}
                  onChange={(next) => {
                    if (canEdit) updateField(field.key, next);
                  }}
                />
              }
            />
            {infoOpen && hasDesc && <div className="dme-row-desc">{field.meta.description}</div>}
          </div>
        );
      }
      return (
        <div className="dme-row-wrap" key={field.key}>
          <SettingsRow
            label={field.label}
            stack
            value={
              <span className="dme-inline-meta">
                <span className="dme-env-tag">{field.key}</span>
                {isDirty && <span className="dme-dirty-dot" />}
                {hasDesc && (
                  <button
                    type="button"
                    className={`dme-icon-tiny${infoOpen ? " is-active" : ""}`}
                    aria-label="查看说明"
                    onClick={() =>
                      setExpandedInfoKeys((p) => ({ ...p, [field.key]: !p[field.key] }))
                    }
                  >
                    <IcoInfo size={13} />
                  </button>
                )}
              </span>
            }
            control={
              <select
                className="spg-input dme-select"
                value={val || opts[0]}
                disabled={!canEdit}
                onChange={(e) => updateField(field.key, e.target.value)}
              >
                {opts.map((o) => (
                  <option key={o} value={o}>
                    {optLabels[o] || o}
                  </option>
                ))}
              </select>
            }
          />
          {infoOpen && hasDesc && <div className="dme-row-desc">{field.meta.description}</div>}
        </div>
      );
    }

    // 5. 数值类型
    if (field.meta.type === "number") {
      return (
        <div className="dme-row-wrap" key={field.key}>
          <SettingsRow
            label={field.label}
            value={
              <span className="dme-inline-meta">
                <span className="dme-env-tag">{field.key}</span>
                {isDirty && <span className="dme-dirty-dot" />}
                {hasDesc && (
                  <button
                    type="button"
                    className={`dme-icon-tiny${infoOpen ? " is-active" : ""}`}
                    aria-label="查看说明"
                    onClick={() =>
                      setExpandedInfoKeys((p) => ({ ...p, [field.key]: !p[field.key] }))
                    }
                  >
                    <IcoInfo size={13} />
                  </button>
                )}
              </span>
            }
            control={
              <div className="spg-inline-group">
                <input
                  type="number"
                  className="spg-input dme-num-input"
                  min={field.meta.min}
                  max={field.meta.max}
                  value={val}
                  disabled={!canEdit}
                  placeholder={field.effectiveDisplay || "默认"}
                  onChange={(e) => updateField(field.key, e.target.value)}
                />
                {field.meta.min !== undefined && field.meta.max !== undefined && (
                  <span className="dme-sub-label">
                    {field.meta.min}–{field.meta.max}
                  </span>
                )}
              </div>
            }
          />
          {infoOpen && hasDesc && <div className="dme-row-desc">{field.meta.description}</div>}
        </div>
      );
    }

    // 6. 渐变色带 / ASS 字体组合输入
    if (field.key === "GRADIENT_COLORS") {
      return (
        <div className="spg-row is-block" key={field.key}>
          {labelNode}
          {descBlock}
          <div className="dme-source-pool">
            {GRADIENT_PRESETS.map((p) => (
              <button
                key={p.id}
                type="button"
                disabled={!canEdit}
                className={`spg-chip${val.trim().toLowerCase() === p.id ? " on" : ""}`}
                onClick={() => updateField(field.key, p.id)}
              >
                {p.label}
              </button>
            ))}
          </div>
          <input
            type="text"
            className="spg-input"
            value={val}
            disabled={!canEdit}
            placeholder="预设名称或十进制色值逗号分隔，如 16478873,3389695"
            onChange={(e) => updateField(field.key, e.target.value)}
          />
        </div>
      );
    }

    if (field.key === "ASS_FONT_NAME") {
      const presets = field.meta.options?.length ? field.meta.options : ASS_FONT_PRESETS;
      return (
        <div className="spg-row is-block" key={field.key}>
          {labelNode}
          {descBlock}
          <div className="spg-input-row">
            <select
              className="spg-input dme-select"
              value={presets.includes(val) ? val : ""}
              disabled={!canEdit}
              onChange={(e) => {
                if (e.target.value) updateField(field.key, e.target.value);
              }}
            >
              <option value="">自定义字体名</option>
              {presets.map((f) => (
                <option key={f} value={f}>
                  {f}
                </option>
              ))}
            </select>
            <input
              type="text"
              className="spg-input"
              value={val}
              disabled={!canEdit}
              placeholder="Microsoft YaHei"
              onChange={(e) => updateField(field.key, e.target.value)}
            />
          </div>
        </div>
      );
    }

    // 7. 远程映射表地址（附带立即刷新按钮）
    if (
      field.key === "TITLE_MAPPING_TABLE_URL" ||
      field.key === "AUTO_MATCH_MAPPING_TABLE_URL"
    ) {
      const kind = field.key === "TITLE_MAPPING_TABLE_URL" ? "title" : "auto";
      return (
        <div className="spg-row is-block" key={field.key}>
          <div className="spg-block-head">
            {labelNode}
            {running && canEdit && (
              <button
                type="button"
                className="spg-btn"
                disabled={mappingBusy !== null}
                onClick={() => void handleRefreshMapping(kind)}
              >
                <IcoRefresh size={13} />
                <span>{mappingBusy === kind ? "刷新中…" : "立即拉取"}</span>
              </button>
            )}
          </div>
          {descBlock}
          <input
            type="text"
            className="spg-input"
            value={val}
            disabled={!canEdit}
            placeholder="留空关闭，支持 HTTP/HTTPS 文本直链"
            onChange={(e) => updateField(field.key, e.target.value)}
          />
        </div>
      );
    }

    // 8. 多行文本 / 映射表 / 正则表达式
    if (MULTILINE_ENV_KEYS.has(field.key) || field.meta.type === "map" || val.includes("\n")) {
      return (
        <div className="spg-row is-block" key={field.key}>
          {labelNode}
          {descBlock}
          <textarea
            className="spg-textarea dme-mono-area"
            rows={field.key === "AI_MATCH_PROMPT" ? 5 : 2}
            value={val}
            disabled={!canEdit}
            placeholder={
              field.effectiveDisplay && field.effectiveDisplay !== val
                ? `当前生效：${field.effectiveDisplay.slice(0, 80)}`
                : "留空使用默认配置"
            }
            onChange={(e) => updateField(field.key, e.target.value)}
          />
        </div>
      );
    }

    // 9. 默认单行文本（含敏感字段显隐切换）
    return (
      <div className="spg-row is-block" key={field.key}>
        {labelNode}
        {descBlock}
        <div className="spg-input-row">
          <input
            type={isSensitive && !isRevealed ? "password" : "text"}
            className="spg-input"
            value={val}
            disabled={!canEdit}
            placeholder={
              !isSensitive && field.effectiveDisplay
                ? `当前生效：${field.effectiveDisplay}`
                : "留空使用默认配置"
            }
            onChange={(e) => updateField(field.key, e.target.value)}
          />
          {isSensitive && (
            <button
              type="button"
              className="spg-btn"
              onClick={() =>
                setRevealedKeys((prev) => ({ ...prev, [field.key]: !prev[field.key] }))
              }
              aria-label={isRevealed ? "隐藏内容" : "显示内容"}
            >
              {isRevealed ? <IcoEyeOff size={14} /> : <IcoEye size={14} />}
            </button>
          )}
        </div>
      </div>
    );
  };

  return (
    <div className="dme-tab-pane">
      {/* 顶部工具栏：搜索 + 导出/导入/清理缓存 */}
      <div className="dme-toolbar">
        <div className="dme-search-box">
          <IcoSearch size={14} className="dme-search-ico" />
          <input
            type="text"
            className="dme-search-input"
            value={searchQuery}
            onChange={(e) => setSearchQuery(e.target.value)}
            placeholder="搜索配置项名称、环境变量键或说明"
            aria-label="搜索配置项"
          />
          {searchQuery && (
            <button
              type="button"
              className="dme-icon-tiny"
              onClick={() => setSearchQuery("")}
              aria-label="清除搜索"
            >
              <IcoX size={13} />
            </button>
          )}
        </div>
        <div className="spg-inline-group">
          <button type="button" className="spg-btn" onClick={handleExport}>
            <IcoDownload size={13} />
            <span>导出</span>
          </button>
          {canEdit && (
            <>
              <button
                type="button"
                className="spg-btn"
                disabled={saving}
                onClick={() => importInputRef.current?.click()}
              >
                <IcoUpload size={13} />
                <span>导入</span>
              </button>
              <input
                ref={importInputRef}
                type="file"
                accept=".json,application/json"
                hidden
                onChange={(e) => void handleImportFile(e.target.files?.[0])}
              />
            </>
          )}
          {canEdit && running && (
            <button
              type="button"
              className="spg-btn is-danger"
              onClick={() => setCacheModalOpen(true)}
            >
              <IcoTrash size={13} />
              <span>清理缓存</span>
            </button>
          )}
        </div>
      </div>

      {/* 分类胶囊条 */}
      <div className="dme-cat-bar" role="tablist" aria-label="配置分类">
        {ENV_CATEGORY_ORDER.map((cat) => {
          const on = !searchQuery && activeCategory === cat;
          return (
            <button
              key={cat}
              type="button"
              role="tab"
              aria-selected={on}
              className={`dme-cat-pill${on ? " on" : ""}`}
              onClick={() => {
                setSearchQuery("");
                setActiveCategory(cat);
              }}
            >
              <span>{ENV_CATEGORY_META[cat].label}</span>
              <span className="dme-cat-num">{categoryCounts[cat] ?? 0}</span>
            </button>
          );
        })}
        <button
          type="button"
          role="tab"
          aria-selected={!searchQuery && activeCategory === "all"}
          className={`dme-cat-pill${!searchQuery && activeCategory === "all" ? " on" : ""}`}
          onClick={() => {
            setSearchQuery("");
            setActiveCategory("all");
          }}
        >
          <span>全部</span>
          <span className="dme-cat-num">{categoryCounts.all ?? 0}</span>
        </button>
      </div>

      {/* 分组卡片内容 */}
      {groupedSections.length === 0 ? (
        <div className="dme-empty-card">未找到匹配的配置项</div>
      ) : (
        <div className="spg-section">
          {groupedSections.map((grp) => (
            <SettingsGroup
              key={grp.id}
              title={
                searchQuery || activeCategory === "all"
                  ? `${ENV_CATEGORY_META[grp.category].label} / ${grp.title}`
                  : grp.title
              }
              action={renderGroupAction(grp.title)}
            >
              {grp.title === "AI 辅助匹配" && aiVerifyMsg && (
                <div className="spg-row is-block">
                  <div className={`spg-feedback${aiVerifyMsg.ok ? " ok" : " err"}`}>
                    {aiVerifyMsg.text}
                  </div>
                </div>
              )}
              {grp.title === "NipaPlay 中转弹弹play" && ddpVerifyMsg && (
                <div className="spg-row is-block">
                  <div className={`spg-feedback${ddpVerifyMsg.ok ? " ok" : " err"}`}>
                    {ddpVerifyMsg.text}
                  </div>
                </div>
              )}
              {grp.items.map(renderField)}
            </SettingsGroup>
          ))}
        </div>
      )}

      {/* 浮动待保存提示栏 */}
      {canEdit && dirtyCount > 0 && (
        <div className="dme-save-bar">
          <span className="dme-save-bar-text">已修改 {dirtyCount} 项配置，尚未保存</span>
          <div className="spg-inline-group">
            <button
              type="button"
              className="spg-btn"
              disabled={saving}
              onClick={discardChanges}
            >
              放弃更改
            </button>
            <button
              type="button"
              className="spg-btn is-primary"
              disabled={saving}
              onClick={() => void handleSaveAll()}
            >
              <IcoCheck size={14} />
              <span>{saving ? "保存中…" : "保存并热生效"}</span>
            </button>
          </div>
        </div>
      )}

      <CacheClearModal
        open={cacheModalOpen}
        onClose={() => setCacheModalOpen(false)}
        onCleared={() => void onReload()}
      />
    </div>
  );
}
