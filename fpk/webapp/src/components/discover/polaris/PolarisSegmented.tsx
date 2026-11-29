/* Polaris 风格分段控件（对照 Polaris main.css .pw-disc-seg）：
   内置 ResizeObserver 测量当前激活槽的真实位置与宽度，驱动弹簧滑块 thumb 无缝移动。 */
import { useLayoutEffect, useRef, useState } from "react";

export function PolarisSegmented<T extends string>({
  options,
  value,
  onChange,
  ariaLabel,
}: {
  options: { key: T; label: string }[];
  value: T;
  onChange: (next: T) => void;
  ariaLabel: string;
}) {
  const wrapRef = useRef<HTMLDivElement | null>(null);
  const btnRefs = useRef<Record<string, HTMLButtonElement | null>>({});
  const [thumb, setThumb] = useState<{ left: number; width: number } | null>(null);
  const [noAnim, setNoAnim] = useState(true);

  useLayoutEffect(() => {
    const measure = () => {
      const wrap = wrapRef.current;
      const btn = btnRefs.current[value];
      if (!wrap || !btn) return;
      const wr = wrap.getBoundingClientRect();
      const br = btn.getBoundingClientRect();
      setThumb({ left: br.left - wr.left, width: br.width });
    };
    measure();
    const id = requestAnimationFrame(() => setNoAnim(false));
    const ro = typeof ResizeObserver !== "undefined" ? new ResizeObserver(measure) : null;
    if (ro && wrapRef.current) ro.observe(wrapRef.current);
    return () => {
      cancelAnimationFrame(id);
      ro?.disconnect();
    };
  }, [value, options.length]);

  return (
    <div
      ref={wrapRef}
      className={`pdisc-seg${thumb ? " has-thumb" : ""}${noAnim ? " no-anim" : ""}`}
      role="tablist"
      aria-label={ariaLabel}
    >
      <span
        className="pdisc-seg-thumb"
        aria-hidden="true"
        style={thumb ? { transform: `translateX(${thumb.left - 3}px)`, width: `${thumb.width}px` } : undefined}
      />
      {options.map((opt) => {
        const on = opt.key === value;
        return (
          <button
            key={opt.key}
            ref={(el) => {
              btnRefs.current[opt.key] = el;
            }}
            type="button"
            role="tab"
            aria-selected={on}
            className={`pdisc-seg-btn${on ? " is-on" : ""}`}
            onClick={() => onChange(opt.key)}
          >
            {opt.label}
          </button>
        );
      })}
    </div>
  );
}
