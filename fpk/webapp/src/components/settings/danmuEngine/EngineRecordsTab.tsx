// components/settings/danmuEngine/EngineRecordsTab.tsx —— 请求记录与接口处理流水线诊断视图。
import { useCallback, useEffect, useMemo, useState } from "react";
import {
  ChevronDown as IcoDown,
  ChevronLeft as IcoBack,
  ChevronRight as IcoRight,
  RefreshCw as IcoRefresh,
} from "@/components/icons";
import { fetchInterfaceDetail, fetchRequestRecords } from "../../../lib/builtinDanmu/api";
import {
  ENV_CATEGORY_META,
  ENV_FIELD_LABELS,
  TRACE_FIELD_LABELS,
  TRACE_STEP_STATUS_LABELS,
} from "../../../lib/builtinDanmu/catalog";
import { safeDecodePath } from "../../../lib/builtinDanmu/logParser";
import type {
  EnvCategoryKey,
  InterfaceTraceDetail,
  RequestRecordItem,
  TraceStep,
} from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup, SettingsSegmented } from "../SettingsControls";

type ConfigFilterMode = "all" | "used" | "hit";

const CONFIG_FILTER_OPTIONS: { value: ConfigFilterMode; label: string }[] = [
  { value: "all", label: "全部配置" },
  { value: "used", label: "仅已读取" },
  { value: "hit", label: "仅已命中" },
];

function formatStructuredVal(v: unknown): string {
  if (v === null || v === undefined) return "无";
  if (typeof v === "boolean") return v ? "是" : "否";
  if (typeof v === "number" || typeof v === "string") return String(v);
  try {
    return JSON.stringify(v, null, 2);
  } catch {
    return String(v);
  }
}

function renderKVObject(obj?: Record<string, unknown>) {
  if (!obj || Object.keys(obj).length === 0) return null;
  return (
    <div className="dme-kv-grid">
      {Object.entries(obj).map(([k, v]) => (
        <div className="dme-kv-cell" key={k}>
          <div className="dme-kv-key">
            <span>{TRACE_FIELD_LABELS[k] || k}</span>
            {TRACE_FIELD_LABELS[k] && <span className="dme-env-tag">{k}</span>}
          </div>
          <div className="dme-kv-val">{formatStructuredVal(v)}</div>
        </div>
      ))}
    </div>
  );
}

export function EngineRecordsTab({ running }: { running: boolean }) {
  const [records, setRecords] = useState<RequestRecordItem[]>([]);
  const [todayReqNum, setTodayReqNum] = useState(0);
  const [loading, setLoading] = useState(false);

  // 详情视图状态
  const [selectedReqId, setSelectedReqId] = useState<string | null>(null);
  const [detail, setDetail] = useState<InterfaceTraceDetail | null>(null);
  const [detailBusy, setDetailBusy] = useState(false);
  const [detailErr, setDetailErr] = useState("");
  const [expandedSteps, setExpandedSteps] = useState<Record<number, boolean>>({});
  const [cfgFilter, setCfgFilter] = useState<ConfigFilterMode>("used");

  const loadRecords = useCallback(async () => {
    if (!running) return;
    setLoading(true);
    try {
      const res = await fetchRequestRecords();
      setRecords(Array.isArray(res.records) ? res.records : []);
      setTodayReqNum(Number(res.todayReqNum || 0));
    } catch (e) {
      showAppToast(`加载请求记录失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, [running]);

  useEffect(() => {
    void loadRecords();
  }, [loadRecords]);

  const openDetail = async (requestId: string) => {
    setSelectedReqId(requestId);
    setDetail(null);
    setDetailErr("");
    setDetailBusy(true);
    setExpandedSteps({});
    setCfgFilter("used");
    try {
      const trace = await fetchInterfaceDetail(requestId);
      setDetail(trace);
    } catch (e) {
      setDetailErr(e instanceof Error ? e.message : String(e));
    } finally {
      setDetailBusy(false);
    }
  };

  const filteredConfigs = useMemo(() => {
    if (!detail?.configs) return [];
    return detail.configs.filter((c) => {
      if (cfgFilter === "hit") return c.hit === true;
      if (cfgFilter === "used") return c.used;
      return true;
    });
  }, [detail, cfgFilter]);

  if (!running) {
    return (
      <div className="dme-empty-card">
        内置弹幕引擎当前未运行，请先开启引擎后再查看请求记录与流水线诊断
      </div>
    );
  }

  // ── 接口处理详情子视图 ──
  if (selectedReqId) {
    return (
      <div className="dme-tab-pane">
        <div className="dme-detail-nav">
          <button
            type="button"
            className="spg-btn"
            onClick={() => {
              setSelectedReqId(null);
              setDetail(null);
              setDetailErr("");
            }}
          >
            <IcoBack size={14} />
            <span>返回请求记录</span>
          </button>
          <button
            type="button"
            className="spg-btn"
            disabled={detailBusy}
            onClick={() => void openDetail(selectedReqId)}
          >
            <IcoRefresh size={13} />
            <span>刷新详情</span>
          </button>
        </div>

        {detailBusy && <div className="dme-empty-card">正在加载接口处理详情…</div>}

        {!detailBusy && detailErr && (
          <div className="dme-empty-card is-err">{detailErr}</div>
        )}

        {!detailBusy && detail && (
          <div className="spg-section">
            {/* 1. 总览 */}
            <SettingsGroup title="请求总览">
              <div className="spg-row is-block">
                <div className="dme-trace-overview">
                  <div className="dme-trace-stat">
                    <span className="dme-sub-label">方法与状态</span>
                    <span className="dme-field-title">
                      {detail.method} {detail.statusCode ?? "-"}
                    </span>
                  </div>
                  <div className="dme-trace-stat">
                    <span className="dme-sub-label">总耗时</span>
                    <span className="dme-field-title">{detail.totalMs ?? 0} ms</span>
                  </div>
                  <div className="dme-trace-stat">
                    <span className="dme-sub-label">准备 / 处理耗时</span>
                    <span className="dme-field-title">
                      {detail.prepareMs ?? 0} ms / {detail.handlerMs ?? 0} ms
                    </span>
                  </div>
                  <div className="dme-trace-stat">
                    <span className="dme-sub-label">客户端 IP</span>
                    <span className="dme-field-title">{detail.clientIp || "-"}</span>
                  </div>
                  <div className="dme-trace-stat is-full">
                    <span className="dme-sub-label">接口路径</span>
                    <span className="spg-val-mono">
                      {safeDecodePath((detail.path || "") + (detail.query || ""))}
                    </span>
                  </div>
                  {detail.timestamp && (
                    <div className="dme-trace-stat is-full">
                      <span className="dme-sub-label">请求时间</span>
                      <span className="dme-item-sub">
                        {new Date(detail.timestamp).toLocaleString("zh-CN")}
                      </span>
                    </div>
                  )}
                </div>
              </div>
            </SettingsGroup>

            {/* 2. 结果诊断 */}
            {detail.diagnosis && (
              <SettingsGroup title="结果诊断">
                <div className="spg-row is-block">
                  <div
                    className={`dme-diag-banner${detail.diagnosis.zeroStep ? " is-warn" : ""}`}
                  >
                    <div className="dme-field-title">{detail.diagnosis.conclusion}</div>
                    {detail.diagnosis.chain && detail.diagnosis.chain.length > 0 && (
                      <div className="dme-diag-chain">
                        {detail.diagnosis.chain.map((node, i) => (
                          <span className="dme-diag-node-wrap" key={`${node.name}-${i}`}>
                            {i > 0 && <span className="dme-diag-arrow">→</span>}
                            <span
                              className={`dme-badge${node.zero ? " is-err" : " is-accent"}`}
                            >
                              {node.name}{" "}
                              {node.rawCount !== undefined && node.rawCount !== null
                                ? `${node.rawCount}→${node.count}`
                                : node.count}
                            </span>
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                </div>
              </SettingsGroup>
            )}

            {/* 3. 处理流水线 */}
            <SettingsGroup title={`处理流水线（${detail.steps.length} 步）`}>
              <div className="spg-row is-block">
                <div className="dme-list-stack">
                  {detail.steps.map((st: TraceStep, idx: number) => {
                    const open = !!expandedSteps[idx];
                    const hasDetail = Boolean(
                      (st.inputs && Object.keys(st.inputs).length > 0) ||
                        (st.outputs && Object.keys(st.outputs).length > 0) ||
                        st.error ||
                        (st.changes && st.changes.length > 0) ||
                        (st.table && st.table.rows?.length > 0),
                    );
                    const statusKey = st.status || "ok";
                    return (
                      <div className="dme-collapse-card" key={`${st.name}-${idx}`}>
                        <button
                          type="button"
                          className="dme-collapse-toggle dme-step-head"
                          disabled={!hasDetail}
                          onClick={() =>
                            setExpandedSteps((prev) => ({ ...prev, [idx]: !prev[idx] }))
                          }
                        >
                          {hasDetail ? (
                            open ? (
                              <IcoDown size={14} />
                            ) : (
                              <IcoRight size={14} />
                            )
                          ) : (
                            <span className="dme-step-spacer" />
                          )}
                          <span className="dme-item-title">{st.name}</span>
                          <span className={`dme-step-badge is-${statusKey}`}>
                            {TRACE_STEP_STATUS_LABELS[statusKey] || statusKey}
                          </span>
                          {st.durationMs !== undefined && (
                            <span className="dme-sub-label">{st.durationMs} ms</span>
                          )}
                          {st.reason && <span className="dme-step-reason">{st.reason}</span>}
                        </button>

                        {open && hasDetail && (
                          <div className="dme-collapse-body">
                            {st.error !== undefined && (
                              <div className="spg-feedback err">
                                错误：{formatStructuredVal(st.error)}
                              </div>
                            )}
                            {st.inputs && Object.keys(st.inputs).length > 0 && (
                              <div className="dme-step-block">
                                <div className="dme-sub-label">输入参数</div>
                                {renderKVObject(st.inputs)}
                              </div>
                            )}
                            {st.outputs && Object.keys(st.outputs).length > 0 && (
                              <div className="dme-step-block">
                                <div className="dme-sub-label">输出结果</div>
                                {renderKVObject(st.outputs)}
                              </div>
                            )}
                            {st.changes && st.changes.length > 0 && (
                              <div className="dme-step-block">
                                <div className="dme-sub-label">规则与变更明细</div>
                                <div className="dme-list-stack">
                                  {st.changes.map((ch, ci) => (
                                    <div className="spg-subpanel" key={ci}>
                                      {ch.label && (
                                        <div className="dme-field-title">
                                          {ch.label}
                                          {ch.config && (
                                            <span className="dme-env-tag">{ch.config}</span>
                                          )}
                                        </div>
                                      )}
                                      {ch.before !== undefined && (
                                        <div className="dme-item-sub">
                                          处理前：{formatStructuredVal(ch.before)}
                                        </div>
                                      )}
                                      {ch.after !== undefined && (
                                        <div className="dme-item-sub">
                                          处理后：{formatStructuredVal(ch.after)}
                                        </div>
                                      )}
                                      {ch.removed !== undefined && (
                                        <div className="dme-item-sub">
                                          已剔除：{formatStructuredVal(ch.removed)}
                                        </div>
                                      )}
                                    </div>
                                  ))}
                                </div>
                              </div>
                            )}
                          </div>
                        )}
                      </div>
                    );
                  })}
                </div>
              </div>
            </SettingsGroup>

            {/* 4. 配置覆盖 */}
            <SettingsGroup
              title={`配置覆盖（${filteredConfigs.length} 项）`}
              action={
                <SettingsSegmented<ConfigFilterMode>
                  ariaLabel="配置覆盖筛选"
                  compact
                  value={cfgFilter}
                  options={CONFIG_FILTER_OPTIONS}
                  onChange={setCfgFilter}
                />
              }
            >
              <div className="spg-row is-block">
                {filteredConfigs.length === 0 ? (
                  <div className="dme-empty-hint">当前筛选条件下无匹配配置</div>
                ) : (
                  <div className="dme-list-stack">
                    {filteredConfigs.map((c) => (
                      <div className="dme-item-row" key={c.name}>
                        <div className="dme-item-main">
                          <div className="dme-item-title">
                            {ENV_FIELD_LABELS[c.name] || c.name}
                            <span className="dme-env-tag">{c.name}</span>
                            <span className="dme-badge">
                              {c.category === "runtime"
                                ? "运行态"
                                : ENV_CATEGORY_META[c.category as EnvCategoryKey]?.label ||
                                  c.category}
                            </span>
                            {c.hit && <span className="dme-badge is-accent">已命中</span>}
                            {!c.hit && c.used && <span className="dme-badge">已读取</span>}
                          </div>
                          <div className="dme-item-sub">
                            当前值：{formatStructuredVal(c.value).slice(0, 180)}
                          </div>
                        </div>
                      </div>
                    ))}
                  </div>
                )}
              </div>
            </SettingsGroup>
          </div>
        )}
      </div>
    );
  }

  // ── 请求记录列表视图 ──
  return (
    <div className="dme-tab-pane">
      <SettingsGroup
        title={`最近请求记录（今日累计 ${todayReqNum} 次）`}
        action={
          <button
            type="button"
            className="spg-btn"
            disabled={loading}
            onClick={() => void loadRecords()}
          >
            <IcoRefresh size={13} />
            <span>{loading ? "刷新中…" : "刷新"}</span>
          </button>
        }
      >
        <div className="spg-row is-block">
          {records.length === 0 ? (
            <div className="dme-empty-hint">
              {loading ? "加载中…" : "暂无请求记录，发起一次弹幕搜索或播放匹配后即可查看"}
            </div>
          ) : (
            <div className="dme-list-stack">
              {records.map((rec, idx) => {
                const status = Number(rec.statusCode || 0);
                const statusCls =
                  status >= 400 ? "is-err" : status >= 300 ? "is-warn" : status > 0 ? "is-ok" : "";
                const hasParams = rec.params && Object.keys(rec.params).length > 0;
                return (
                  <div
                    className={`dme-record-card${rec.requestId ? " is-clickable" : ""}`}
                    key={`${rec.requestId || idx}-${rec.timestamp || idx}`}
                    onClick={() => rec.requestId && void openDetail(rec.requestId)}
                  >
                    <div className="dme-record-top">
                      <span className="dme-method-badge">{rec.method || "GET"}</span>
                      {status > 0 && (
                        <span className={`dme-status-badge ${statusCls}`}>{status}</span>
                      )}
                      <span className="dme-record-path">{safeDecodePath(rec.interface)}</span>
                      {rec.requestId && (
                        <button
                          type="button"
                          className="spg-btn"
                          onClick={(e) => {
                            e.stopPropagation();
                            void openDetail(rec.requestId!);
                          }}
                        >
                          查看详情
                        </button>
                      )}
                    </div>
                    <div className="dme-record-meta">
                      <span>
                        {rec.timestamp ? new Date(rec.timestamp).toLocaleString("zh-CN") : ""}
                      </span>
                      {rec.clientIp && <span>IP {rec.clientIp}</span>}
                    </div>
                    {hasParams && (
                      <pre className="dme-record-params">
                        {JSON.stringify(rec.params, null, 2)}
                      </pre>
                    )}
                  </div>
                );
              })}
            </div>
          )}
        </div>
      </SettingsGroup>
    </div>
  );
}
