// player/danmaku/DanmakuFrameTimeSmoother.ts
// 弹幕帧间隔平滑器（借鉴 open-ani/animeko FrameTimeSmoother，与 Android 端保持同参数）：
// - 通过不对称低通 EMA 估计刷新周期，消除单次掉帧或调度抖动后弹幕“停顿 -> 突然加速追赶”；
// - 偏短 4 帧快速跟进刷新率升高；偏长 24 帧才判定刷新率降低；≥250ms 的真实长间隔直接透传。

const MIN_PERIOD_MS = 1000 / 240;
const MAX_PERIOD_MS = 1000 / 15;

export class DanmakuFrameTimeSmoother {
  private periodMs = 0;
  private sampleCount = 0;
  private deviationRun = 0;

  constructor(
    private readonly smoothingFactor = 1 / 64,
    private readonly trackingFactor = 1 / 4,
    private readonly rateChangeTolerance = 0.125,
    private readonly trackingTolerance = 0.03,
    private readonly shorterRunLength = 4,
    private readonly longerRunLength = 24,
    private readonly snapThresholdMs = 250,
  ) {}

  private get isTrackingRateChange(): boolean {
    return this.deviationRun >= this.longerRunLength || this.deviationRun <= -this.shorterRunLength;
  }

  reset(): void {
    this.periodMs = 0;
    this.sampleCount = 0;
    this.deviationRun = 0;
  }

  smooth(rawDeltaMs: number): number {
    if (!Number.isFinite(rawDeltaMs) || rawDeltaMs <= 0) return 0;

    if (rawDeltaMs >= this.snapThresholdMs) {
      this.deviationRun = 0;
      return rawDeltaMs;
    }

    if (this.periodMs === 0) {
      this.periodMs = Math.max(MIN_PERIOD_MS, Math.min(MAX_PERIOD_MS, rawDeltaMs));
      this.sampleCount = 1;
      return rawDeltaMs;
    }

    const clamped = Math.max(
      MIN_PERIOD_MS,
      Math.min(MAX_PERIOD_MS, Math.max(this.periodMs * 0.5, Math.min(this.periodMs * 2, rawDeltaMs))),
    );
    const deviation = clamped - this.periodMs;
    const tolerance = this.periodMs * (this.isTrackingRateChange ? this.trackingTolerance : this.rateChangeTolerance);

    if (deviation > tolerance) {
      this.deviationRun = this.deviationRun > 0 ? this.deviationRun + 1 : 1;
    } else if (deviation < -tolerance) {
      this.deviationRun = this.deviationRun < 0 ? this.deviationRun - 1 : -1;
    } else {
      this.deviationRun = 0;
    }

    let factor: number;
    if (this.isTrackingRateChange) {
      factor = this.trackingFactor;
    } else if (deviation > 0 && this.deviationRun > 1) {
      factor = this.smoothingFactor / this.deviationRun;
    } else {
      factor = Math.max(this.smoothingFactor, 1 / (this.sampleCount + 1));
    }

    this.periodMs = Math.max(MIN_PERIOD_MS, Math.min(MAX_PERIOD_MS, this.periodMs + deviation * factor));
    if (this.sampleCount < Number.MAX_SAFE_INTEGER) this.sampleCount += 1;
    return this.periodMs;
  }
}
