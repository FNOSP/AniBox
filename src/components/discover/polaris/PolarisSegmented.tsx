/* Polaris 风格分段控件（对照 Polaris main.css .pw-disc-seg）：
   内置 ResizeObserver 测量当前激活槽的真实位置与宽度，驱动弹簧滑块 thumb 无缝移动。
   [lc-2641] 玻璃底换成通用「环境融合胶囊」（.ctab + useCapsuleLens）：
   与首页浮层胶囊同一套透色折射玻璃，滑块本体也换成半透明白药丸（.ctab-ind i）。 */
import { useLayoutEffect, useRef, useState } from "react";
import { useCapsuleLens } from "../../../lib/liquid/useCapsuleLens";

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
  const lens = useCapsuleLens(wrapRef);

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
      className={`pdisc-seg ${lens.cls}${thumb ? " has-thumb" : ""}${noAnim ? " no-anim" : ""}`}
      style={lens.style}
      role="tablist"
      aria-label={ariaLabel}
    >
      <span
        className="pdisc-seg-thumb ctab-ind"
        aria-hidden="true"
        style={thumb ? { transform: `translateX(${thumb.left - 3}px)`, width: `${thumb.width}px` } : undefined}
      >
        <i />
      </span>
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
            className={`pdisc-seg-btn ctab-tab${on ? " is-on" : ""}`}
            onClick={() => onChange(opt.key)}
          >
            {opt.label}
          </button>
        );
      })}
    </div>
  );
}
