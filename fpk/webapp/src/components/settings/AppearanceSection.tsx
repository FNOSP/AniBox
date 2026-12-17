// components/settings/AppearanceSection.tsx —— 「外观与布局」设置分组。
// 所有写入键均为服务端 userPrefSettingKeys 允许项或本地主题，管理员与普通用户均可正常保存。
import type { AppSettings } from "../../types";
import { SettingsGroup, SettingsRow, SettingsSegmented, SettingsSwitch } from "./SettingsControls";

const SCALE_OPTIONS: { value: string; label: string }[] = [
  { value: "1", label: "100%" },
  { value: "1.1", label: "110%" },
  { value: "1.15", label: "115%" },
  { value: "1.2", label: "120%" },
  { value: "1.25", label: "125%" },
  { value: "1.35", label: "135%" },
  { value: "1.5", label: "150%" },
];

export function AppearanceSection({
  theme,
  onChangeTheme,
  settings,
  patchSettings,
}: {
  theme: "light" | "dark";
  onChangeTheme: (next: "light" | "dark") => void;
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
}) {
  const detailStyle = settings.detailStyle ?? "polaris";
  const scaleStr = String(settings.uiScale ?? 1.2);
  const effectiveScale = SCALE_OPTIONS.some((o) => o.value === scaleStr) ? scaleStr : "1.2";

  return (
    <div className="spg-section">
      <SettingsGroup title="显示外观">
        <SettingsRow
          label="界面主题"
          control={
            <SettingsSegmented
              ariaLabel="界面主题"
              value={theme}
              options={[
                { value: "light", label: "浅色" },
                { value: "dark", label: "深色" },
              ]}
              onChange={onChangeTheme}
            />
          }
        />
        <SettingsRow
          label="界面缩放"
          stack
          control={
            <div className="spg-scale-bar" role="radiogroup" aria-label="界面缩放">
              {SCALE_OPTIONS.map((opt) => {
                const active = effectiveScale === opt.value;
                return (
                  <button
                    key={opt.value}
                    type="button"
                    role="radio"
                    aria-checked={active}
                    className={`spg-scale-pill${active ? " on" : ""}`}
                    onClick={() => {
                      if (!active) void patchSettings({ uiScale: Number(opt.value) });
                    }}
                  >
                    {opt.label}
                  </button>
                );
              })}
            </div>
          }
        />
      </SettingsGroup>

      <SettingsGroup title="页面版式">
        <SettingsRow
          label="启动页"
          control={
            <SettingsSegmented
              ariaLabel="启动页"
              value={settings.launchPage === "discover" ? "discover" : "home"}
              options={[
                { value: "home", label: "首页" },
                { value: "discover", label: "发现" },
              ]}
              onChange={(v) => void patchSettings({ launchPage: v })}
            />
          }
        />
        <SettingsRow
          label="首页轮播样式"
          control={
            <SettingsSegmented
              ariaLabel="首页轮播样式"
              value={settings.carouselStyle === "misty" ? "misty" : "spotlight"}
              options={[
                { value: "spotlight", label: "放映厅" },
                { value: "misty", label: "横滑" },
              ]}
              onChange={(v) => void patchSettings({ carouselStyle: v })}
            />
          }
        />
        <SettingsRow
          label="轮播透明标题"
          control={
            <SettingsSwitch
              ariaLabel="轮播透明标题"
              checked={settings.carouselLogo !== false}
              onChange={(v) => void patchSettings({ carouselLogo: v })}
            />
          }
        />
        <SettingsRow
          label="4K 高清剧照"
          control={
            <SettingsSwitch
              ariaLabel="4K 高清剧照"
              checked={!!settings.hdStills4k}
              onChange={(v) => void patchSettings({ hdStills4k: v })}
            />
          }
        />
        <SettingsRow
          label="详情页版式"
          control={
            <SettingsSegmented
              ariaLabel="详情页版式"
              value={detailStyle === "original" ? "original" : "polaris"}
              options={[
                { value: "polaris", label: "影院" },
                { value: "original", label: "原版" },
              ]}
              onChange={(v) => void patchSettings({ detailStyle: v })}
            />
          }
        />
        {detailStyle === "original" && (
          <SettingsRow
            label="电影详情版式"
            control={
              <SettingsSegmented
                ariaLabel="电影详情版式"
                value={settings.movieDetailStyle === "classic" ? "classic" : "editorial"}
                options={[
                  { value: "editorial", label: "杂志" },
                  { value: "classic", label: "经典" },
                ]}
                onChange={(v) => void patchSettings({ movieDetailStyle: v })}
              />
            }
          />
        )}
      </SettingsGroup>
    </div>
  );
}
