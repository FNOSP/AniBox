/* 全局渲染错误边界组件：捕获子树未处理异常，避免透明无边框窗口退化为无法交互的纯白亚克力框。 */
import { Component, type ErrorInfo, type ReactNode } from "react";
import {
  closeCurrentWindowSafely,
  copyCrashTextSafely,
  formatCrashDetail,
  formatCrashSummary,
} from "../../lib/crashReport";
import { AlertTriangle, Check, ChevronDown, Copy, RefreshCw, RotateCcw, X } from "../icons";

interface AppErrorBoundaryProps {
  children: ReactNode;
}

interface AppErrorBoundaryState {
  hasError: boolean;
  summary: string;
  detail: string;
  detailOpen: boolean;
  copied: boolean;
}

const INITIAL_STATE: AppErrorBoundaryState = {
  hasError: false,
  summary: "",
  detail: "",
  detailOpen: false,
  copied: false,
};

export class AppErrorBoundary extends Component<AppErrorBoundaryProps, AppErrorBoundaryState> {
  private copyTimer: number | null = null;

  constructor(props: AppErrorBoundaryProps) {
    super(props);
    this.state = INITIAL_STATE;
  }

  static getDerivedStateFromError(error: unknown): Partial<AppErrorBoundaryState> {
    return {
      hasError: true,
      summary: formatCrashSummary(error),
      detail: formatCrashDetail(error),
    };
  }

  componentDidCatch(error: Error, info: ErrorInfo): void {
    const detail = formatCrashDetail(error, info.componentStack ?? undefined);
    this.setState({ detail });
    console.error("[AniBox] 捕获未处理的渲染异常:\n" + detail);
  }

  componentWillUnmount(): void {
    if (this.copyTimer !== null) {
      window.clearTimeout(this.copyTimer);
      this.copyTimer = null;
    }
  }

  private handleReload = (): void => {
    window.location.reload();
  };

  private handleRecover = (): void => {
    this.setState(INITIAL_STATE);
  };

  private handleCopy = (): void => {
    void copyCrashTextSafely(this.state.detail).then((ok) => {
      if (!ok) return;
      this.setState({ copied: true });
      if (this.copyTimer !== null) window.clearTimeout(this.copyTimer);
      this.copyTimer = window.setTimeout(() => {
        this.copyTimer = null;
        this.setState({ copied: false });
      }, 2000);
    });
  };

  private handleToggleDetail = (): void => {
    this.setState((prev) => ({ detailOpen: !prev.detailOpen }));
  };

  private handleCloseWindow = (): void => {
    void closeCurrentWindowSafely();
  };

  render(): ReactNode {
    if (!this.state.hasError) {
      return this.props.children;
    }

    const { summary, detail, detailOpen, copied } = this.state;

    return (
      <div className="err-boundary-shell" role="alert">
        <div className="err-boundary-bar" data-tauri-drag-region>
          <span className="err-boundary-brand">AniBox</span>
          <button
            type="button"
            className="err-boundary-close"
            onClick={this.handleCloseWindow}
            aria-label="关闭窗口"
            title="关闭窗口"
          >
            <X size={16} />
          </button>
        </div>

        <main className="err-boundary-main">
          <section className="err-boundary-card">
            <div className="err-boundary-head">
              <div className="err-boundary-icon" aria-hidden="true">
                <AlertTriangle size={20} />
              </div>
              <div className="err-boundary-titles">
                <h1 className="err-boundary-title">界面发生异常</h1>
                <p className="err-boundary-summary">{summary}</p>
              </div>
            </div>

            <div className="err-boundary-actions">
              <button
                type="button"
                className="err-boundary-btn primary"
                onClick={this.handleReload}
              >
                <RefreshCw size={14} />
                <span>重新加载</span>
              </button>
              <button
                type="button"
                className="err-boundary-btn"
                onClick={this.handleRecover}
              >
                <RotateCcw size={14} />
                <span>尝试恢复</span>
              </button>
              <button
                type="button"
                className="err-boundary-btn"
                onClick={this.handleCopy}
              >
                {copied ? <Check size={14} /> : <Copy size={14} />}
                <span>{copied ? "已复制" : "复制详情"}</span>
              </button>
            </div>

            <button
              type="button"
              className="err-boundary-toggle"
              onClick={this.handleToggleDetail}
              aria-expanded={detailOpen}
            >
              <span className={`err-boundary-chevron${detailOpen ? " open" : ""}`}>
                <ChevronDown size={14} />
              </span>
              <span>{detailOpen ? "收起错误详情" : "查看错误详情"}</span>
            </button>

            {detailOpen && <pre className="err-boundary-stack">{detail}</pre>}
          </section>
        </main>
      </div>
    );
  }
}
