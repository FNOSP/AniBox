// components/settings/SettingsControls.tsx —— 设置页 Apple 风格通用原子控件。
// 包含：分组卡（SettingsGroup）、设置行（SettingsRow）、拨动开关（SettingsSwitch）、
// 分段胶囊（SettingsSegmented）、范围滑块（SettingsSlider）。
import type { ReactNode } from "react";
import { RotateCcw as IcoReset } from "@/components/icons";

export function SettingsGroup({
  title,
  action,
  children,
}: {
  title: string;
  action?: ReactNode;
  children: ReactNode;
}) {
  return (
    <section className="spg-group">
      <div className="spg-group-hd">
        <h3 className="spg-group-title">{title}</h3>
        {action && <div className="spg-group-act">{action}</div>}
      </div>
      <div className="spg-card">{children}</div>
    </section>
  );
}

export function SettingsRow({
  label,
  value,
  control,
  stack = false,
}: {
  label: string;
  value?: ReactNode;
  control?: ReactNode;
  /** 右侧控件较宽（如多档位胶囊/滑块）时允许窄屏自动换行 */
  stack?: boolean;
}) {
  return (
    <div className={`spg-row${stack ? " is-stack" : ""}`}>
      <div className="spg-row-label">
        <span>{label}</span>
        {value !== undefined && <span className="spg-row-val">{value}</span>}
      </div>
      {control !== undefined && <div className="spg-row-ctl">{control}</div>}
    </div>
  );
}

export function SettingsSwitch({
  checked,
  onChange,
  ariaLabel,
  disabled = false,
}: {
  checked: boolean;
  onChange: (next: boolean) => void;
  ariaLabel: string;
  disabled?: boolean;
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={ariaLabel}
      disabled={disabled}
      className={`spg-switch${checked ? " on" : ""}`}
      onClick={() => onChange(!checked)}
    >
      <span className="spg-switch-knob" aria-hidden="true" />
    </button>
  );
}

export function SettingsSegmented<T extends string>({
  options,
  value,
  onChange,
  ariaLabel,
  compact = false,
}: {
  options: { value: T; label: string }[];
  value: T;
  onChange: (next: T) => void;
  ariaLabel: string;
  compact?: boolean;
}) {
  const idx = Math.max(0, options.findIndex((o) => o.value === value));
  const count = Math.max(1, options.length);
  return (
    <div
      className={`spg-seg${compact ? " is-compact" : ""}`}
      role="radiogroup"
      aria-label={ariaLabel}
      style={{ gridTemplateColumns: `repeat(${count}, minmax(0, 1fr))` }}
    >
      <span
        className="spg-seg-thumb"
        aria-hidden="true"
        style={{
          width: `calc((100% - 6px) / ${count})`,
          transform: `translateX(${idx * 100}%)`,
        }}
      />
      {options.map((opt) => {
        const active = opt.value === value;
        return (
          <button
            key={opt.value}
            type="button"
            role="radio"
            aria-checked={active}
            className={`spg-seg-btn${active ? " on" : ""}`}
            onClick={() => {
              if (!active) onChange(opt.value);
            }}
          >
            {opt.label}
          </button>
        );
      })}
    </div>
  );
}

export function SettingsSlider({
  value,
  min,
  max,
  step,
  defaultValue,
  format,
  ariaLabel,
  onChange,
}: {
  value: number;
  min: number;
  max: number;
  step: number;
  defaultValue: number;
  format: (v: number) => string;
  ariaLabel: string;
  onChange: (next: number) => void;
}) {
  const dirty = Math.abs(value - defaultValue) > step * 0.25;
  const pct = Math.max(0, Math.min(100, ((value - min) / (max - min)) * 100));
  return (
    <div className="spg-slider-wrap">
      <input
        type="range"
        className="spg-slider"
        aria-label={ariaLabel}
        min={min}
        max={max}
        step={step}
        value={value}
        style={{ ["--spg-pct" as string]: `${pct}%` }}
        onChange={(e) => onChange(Number(e.target.value))}
      />
      <span className="spg-slider-num">{format(value)}</span>
      <button
        type="button"
        className={`spg-mini-reset${dirty ? " show" : ""}`}
        title="恢复默认"
        aria-label={`恢复${ariaLabel}默认`}
        disabled={!dirty}
        onClick={() => onChange(defaultValue)}
      >
        <IcoReset size={13} />
      </button>
    </div>
  );
}
