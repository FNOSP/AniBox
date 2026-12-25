import { useEffect, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { AlertTriangle as IcoWarn, Ban as IcoBan, CheckCircle2 as IcoOk } from "@/components/icons";
import { SetSelect } from "./SetSelect";
import type { AppSettings } from "../../types";
import { DanmuBiliSection } from "./danmu/DanmuBiliSection";
import { DanmuDandanSection } from "./danmu/DanmuDandanSection";
import { DanmuFilterSection } from "./danmu/DanmuFilterSection";
import { DanmuPixivSection } from "./danmu/DanmuPixivSection";
import {
  ALL_MULTI_AGG_KEYS,
  DIAG_SOURCE_LABEL,
  MULTI_AGG_PLATFORMS,
  parseBases,
  type DiagResult,
  type DiagStatus,
} from "./danmu/danmuTypes";

const diagIcon = (status: DiagStatus) =>
  status === "ok" ? "[OK]" : status === "warn" ? "[WARN]" : "[FAIL]";

const renderDiagIcon = (status: DiagStatus) =>
  status === "ok" ? (
    <IcoOk size={14} />
  ) : status === "warn" ? (
    <IcoWarn size={14} />
  ) : (
    <IcoBan size={14} />
  );

export function DanmuSettingsTab({
  settings,
  onSettings,
}: {
  settings: AppSettings;
  onSettings: (patch: Partial<AppSettings>) => void | Promise<void>;
}) {
  const mountedRef = useRef(true);
  const [dmBases, setDmBases] = useState(() => (settings.danmuApiBases || []).join("\n"));
  const [dmNote, setDmNote] = useState("");
  const [dmTesting, setDmTesting] = useState(false);

  /* [danmaku-diagnose] 手动诊断 */
  const [diagKeyword, setDiagKeyword] = useState("");
  const [diagRunning, setDiagRunning] = useState(false);
  const [diagResult, setDiagResult] = useState<DiagResult | null>(null);
  const [diagError, setDiagError] = useState("");
  const [diagCopied, setDiagCopied] = useState(false);
  const diagCopyTimerRef = useRef<number | null>(null);

  const onSettingsRef = useRef(onSettings);
  onSettingsRef.current = onSettings;

  // 监听播放器端聚合设置变更事件（B 站 / 弹弹play / 屏蔽各自在独立子区块按需拉取）
  useEffect(() => {
    mountedRef.current = true;
    let alive = true;
    let unlisten: (() => void) | null = null;
    void listen<{
      danmuMultiAggregate?: boolean;
      danmuMultiPlatforms?: string[];
      danmuMultiMaxCount?: number;
    }>("danmu-settings-changed", (ev) => {
      if (!alive) return;
      const patch: Partial<AppSettings> = {};
      if (typeof ev.payload?.danmuMultiAggregate === "boolean") {
        patch.danmuMultiAggregate = ev.payload.danmuMultiAggregate;
      }
      if (Array.isArray(ev.payload?.danmuMultiPlatforms)) {
        patch.danmuMultiPlatforms = ev.payload.danmuMultiPlatforms;
      }
      if (typeof ev.payload?.danmuMultiMaxCount === "number") {
        patch.danmuMultiMaxCount = ev.payload.danmuMultiMaxCount;
      }
      if (Object.keys(patch).length > 0) {
        onSettingsRef.current(patch);
      }
    })
      .then((fn) => {
        if (alive) unlisten = fn;
        else fn();
      })
      .catch(() => {});

    return () => {
      alive = false;
      mountedRef.current = false;
      if (diagCopyTimerRef.current !== null) {
        window.clearTimeout(diagCopyTimerRef.current);
        diagCopyTimerRef.current = null;
      }
      if (unlisten) unlisten();
    };
  }, []);

  const saveDanmu = (enabled: boolean, text: string, engine?: "node" | "rust") => {
    onSettings({
      danmuApiEnabled: enabled,
      danmuApiBases: parseBases(text),
      danmuEngine: engine ?? "rust",
    });
  };

  const testDanmu = async () => {
    setDmTesting(true);
    setDmNote("");
    try {
      const list = parseBases(dmBases);
      if (!list.length) {
        const res = await invoke<string>("test_danmu_api", { url: "" });
        if (mountedRef.current) setDmNote(res);
        return;
      }
      const out: string[] = [];
      for (const b of list) {
        out.push(await invoke<string>("test_danmu_api", { url: b }));
      }
      if (mountedRef.current) setDmNote(out.join("　"));
    } catch (e) {
      if (mountedRef.current) setDmNote(String(e));
    } finally {
      if (mountedRef.current) setDmTesting(false);
    }
  };

  const runDiagnose = async () => {
    setDiagRunning(true);
    setDiagError("");
    setDiagCopied(false);
    try {
      const kw = diagKeyword.trim();
      const r = await invoke<DiagResult>("danmaku_diagnose", {
        keyword: kw || null,
      });
      if (mountedRef.current) setDiagResult(r);
    } catch (e) {
      if (mountedRef.current) setDiagError(String(e));
    } finally {
      if (mountedRef.current) setDiagRunning(false);
    }
  };

  const diagPlainText = (r: DiagResult): string => {
    const src = DIAG_SOURCE_LABEL[r.keywordSource] ?? r.keywordSource;
    return [
      `AniBox 弹幕诊断 · 关键词：${r.keyword}（${src}）`,
      `自建接口：${r.enabled ? "已启用" : "未启用"}`,
      ...r.checks.map((c) => `${diagIcon(c.status)} ${c.label}（${c.timeMs}ms）：${c.detail}`),
    ].join("\n");
  };

  const markDiagCopied = () => {
    setDiagCopied(true);
    if (diagCopyTimerRef.current !== null) window.clearTimeout(diagCopyTimerRef.current);
    diagCopyTimerRef.current = window.setTimeout(() => {
      diagCopyTimerRef.current = null;
      if (mountedRef.current) setDiagCopied(false);
    }, 1800);
  };

  const copyDiag = async () => {
    if (!diagResult) return;
    const text = diagPlainText(diagResult);
    try {
      await navigator.clipboard.writeText(text);
      markDiagCopied();
    } catch {
      const ta = document.createElement("textarea");
      ta.value = text;
      ta.style.position = "fixed";
      ta.style.opacity = "0";
      document.body.appendChild(ta);
      ta.select();
      try {
        document.execCommand("copy");
        markDiagCopied();
      } finally {
        document.body.removeChild(ta);
      }
    }
  };

  return (
    <>
      <DanmuBiliSection />

      <div className="set-sec">接口与引擎</div>

      <div className="set-row">
        <div>
          <span className="set-k">自建弹幕接口</span>
          <div className="set-desc">
            填写自部署 danmu_api 地址（若在「NAS 服务」开启共享内置弹幕源会自动合并）；留空时自动使用纯 Rust 的 B站、腾讯、爱奇艺、弹弹play 弹幕。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuApiEnabled ? " on" : ""}`}
          aria-pressed={settings.danmuApiEnabled}
          aria-label="自建弹幕接口"
          onClick={() => saveDanmu(!settings.danmuApiEnabled, dmBases)}
        />
      </div>

      <div className="set-row set-row-col">
        <span className="set-k">自定义服务地址</span>
        <textarea
          className="set-ta"
          rows={2}
          placeholder={
            "每行一条（最多 4 条，故障转移）；留空时自动使用 NAS 内置源或纯 Rust 多源\n示例：http://192.168.31.170:22350/danmu-api"
          }
          value={dmBases}
          disabled={!settings.danmuApiEnabled}
          onChange={(e) => setDmBases(e.target.value)}
          onBlur={() => saveDanmu(settings.danmuApiEnabled, dmBases)}
        />
        <div className="set-actions">
          <input
            className="set-input set-diag-kw"
            placeholder="测试关键词（留空=当前播放标题/内置词）"
            value={diagKeyword}
            disabled={diagRunning}
            onChange={(e) => setDiagKeyword(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === "Enter" && !diagRunning) void runDiagnose();
            }}
          />
          <button className="set-btn" disabled={diagRunning} onClick={() => void runDiagnose()}>
            {diagRunning ? "诊断中…" : "诊断"}
          </button>
          <button className="set-btn" disabled={dmTesting} onClick={() => void testDanmu()}>
            {dmTesting ? "测试中…" : "测试连接"}
          </button>
          <button className="set-btn" onClick={() => saveDanmu(settings.danmuApiEnabled, dmBases)}>
            保存
          </button>
          <span className="set-note">{dmNote}</span>
        </div>
        {(diagRunning || diagResult || diagError) && (
          <div className="set-diag">
            <div className="set-diag-head">
              <span className="set-k">诊断结果</span>
              {diagResult && (
                <span className="set-diag-src">
                  关键词：{diagResult.keyword}（
                  {DIAG_SOURCE_LABEL[diagResult.keywordSource] ?? diagResult.keywordSource}）
                </span>
              )}
              <button className="set-btn" disabled={!diagResult} onClick={() => void copyDiag()}>
                {diagCopied ? "已复制" : "复制诊断信息"}
              </button>
            </div>
            {diagError && <div className="set-diag-err">诊断失败：{diagError}</div>}
            {diagResult && (
              <ul className="set-diag-list">
                {diagResult.checks.map((c) => (
                  <li key={c.id} className={`set-diag-item ${c.status}`}>
                    <span className="set-diag-ico">{renderDiagIcon(c.status)}</span>
                    <span className="set-diag-label">{c.label}</span>
                    <span className="set-diag-time">{c.timeMs}ms</span>
                    <span className="set-diag-detail">{c.detail}</span>
                  </li>
                ))}
              </ul>
            )}
            {diagRunning && <div className="set-diag-run">正在检查…（每项最长 5s）</div>}
          </div>
        )}
      </div>

      <div className="set-row">
        <div>
          <span className="set-k">自建源多元聚合</span>
          <div className="set-desc">
            同时拉取腾讯、哔哩哔哩、优酷、爱奇艺等已命中的官方弹幕并去重合并，关闭则只取首个命中源。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuMultiAggregate !== false ? " on" : ""}`}
          aria-pressed={settings.danmuMultiAggregate !== false}
          aria-label="自建源多元聚合"
          disabled={!settings.danmuApiEnabled}
          onClick={() =>
            onSettings({ danmuMultiAggregate: settings.danmuMultiAggregate === false })
          }
        />
      </div>
      {settings.danmuMultiAggregate !== false && (
        <div className="set-row set-row-col">
          <span className="set-k">聚合平台</span>
          <div className="set-desc">
            勾选参与自建源多元聚合的官方平台，与播放器弹幕聚合设置双向同步。
          </div>
          <div className="set-chips">
            {MULTI_AGG_PLATFORMS.map((p) => {
              const cur =
                settings.danmuMultiPlatforms && settings.danmuMultiPlatforms.length > 0
                  ? settings.danmuMultiPlatforms
                  : ALL_MULTI_AGG_KEYS;
              const on = cur.includes(p.key);
              return (
                <button
                  key={p.key}
                  type="button"
                  className={`set-chip${on ? " on" : ""}`}
                  aria-pressed={on}
                  disabled={!settings.danmuApiEnabled}
                  onClick={() => {
                    const next = on
                      ? cur.filter((k) => k !== p.key)
                      : ALL_MULTI_AGG_KEYS.filter((k) => k === p.key || cur.includes(k));
                    if (next.length === 0) return;
                    onSettings({ danmuMultiPlatforms: next });
                  }}
                >
                  {p.label}
                </button>
              );
            })}
          </div>
        </div>
      )}
      <div className="set-row">
        <div>
          <span className="set-k">单集聚合上限</span>
          <div className="set-desc">
            限制单集聚合合并后的最高弹幕条数（按时间轴均匀采样保留，避免卡顿或内存过高）。
          </div>
        </div>
        <div style={{ minWidth: 168, flexShrink: 0 }}>
          <SetSelect
            label="单集聚合上限"
            value={String(settings.danmuMultiMaxCount ?? 50000)}
            disabled={!settings.danmuApiEnabled}
            options={[
              { value: "0", label: "不限" },
              { value: "10000", label: "10000 条" },
              { value: "30000", label: "30000 条" },
              { value: "50000", label: "50000 条（默认）" },
              { value: "100000", label: "100000 条" },
            ]}
            onChange={(v) => onSettings({ danmuMultiMaxCount: Number(v) })}
          />
        </div>
      </div>

      <DanmuDandanSection settings={settings} onSettings={onSettings} />

      <div className="set-row">
        <div>
          <span className="set-k">弹幕引擎</span>
          <div className="set-desc">纯 Rust 原生引擎（已移除 Node.js 运行时）。</div>
        </div>
        <span className="set-v">Rust</span>
      </div>

      <DanmuPixivSection settings={settings} onSettings={onSettings} />

      {/* ── [lc-2353] 外部平台弹幕源 ── */}
      <div className="set-sec">外部平台弹幕源</div>
      <div className="set-row">
        <div>
          <span className="set-k">腾讯视频</span>
          <div className="set-desc">
            经 360kan 检索腾讯播放页并拉取弹幕，与自建源、B 站、弹弹play 合并去重。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuTencentEnabled !== false ? " on" : ""}`}
          aria-pressed={settings.danmuTencentEnabled !== false}
          aria-label="腾讯视频弹幕源"
          onClick={() =>
            onSettings({ danmuTencentEnabled: settings.danmuTencentEnabled === false })
          }
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">爱奇艺</span>
          <div className="set-desc">
            按集检索爱奇艺并拉取该集弹幕，覆盖国产剧与独播番剧。
          </div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuIqiyiEnabled !== false ? " on" : ""}`}
          aria-pressed={settings.danmuIqiyiEnabled !== false}
          aria-label="爱奇艺弹幕源"
          onClick={() => onSettings({ danmuIqiyiEnabled: settings.danmuIqiyiEnabled === false })}
        />
      </div>
      <div className="set-row">
        <div>
          <span className="set-k">优酷</span>
          <div className="set-desc">仅支持按视频 ID 手动拉取，自动播放链路默认不启用。</div>
        </div>
        <button
          type="button"
          className={`set-sw${settings.danmuYoukuEnabled === true ? " on" : ""}`}
          aria-pressed={settings.danmuYoukuEnabled === true}
          aria-label="优酷弹幕源"
          onClick={() => onSettings({ danmuYoukuEnabled: settings.danmuYoukuEnabled !== true })}
        />
      </div>

      <DanmuFilterSection />
    </>
  );
}
