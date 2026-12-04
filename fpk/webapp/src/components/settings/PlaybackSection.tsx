// components/settings/PlaybackSection.tsx —— 「播放与字幕」设置分组。
// 直接读写 PlayerPage / DanmakuService 同源本地偏好键，进入播放页即时生效。
import { useState } from "react";
import { RotateCcw as IcoReset } from "lucide-react";
import {
  PLAYER_PREF_BOUNDS,
  PLAYER_PREF_KEYS,
  loadPlayerWebPrefs,
  writePrefBool,
  writePrefNum,
  type PlayerWebPrefs,
} from "../../lib/playerPrefs";
import { DanmakuService } from "../../player/danmaku/DanmakuService";
import { showAppToast } from "../../lib/metaApply";
import { SettingsGroup, SettingsRow, SettingsSlider, SettingsSwitch } from "./SettingsControls";

export function PlaybackSection() {
  const [prefs, setPrefs] = useState<PlayerWebPrefs>(loadPlayerWebPrefs);
  const [dmOn, setDmOn] = useState<boolean>(() => DanmakuService.loadEnabled());

  const setBool = (key: keyof Pick<PlayerWebPrefs, "autoNext" | "skipEnabled" | "autoSkip" | "formatBadge">, val: boolean) => {
    writePrefBool(PLAYER_PREF_KEYS[key], val);
    setPrefs((p) => ({ ...p, [key]: val }));
  };

  const setSubScale = (val: number) => {
    const b = PLAYER_PREF_BOUNDS.subScale;
    const next = writePrefNum(PLAYER_PREF_KEYS.subScale, Number(val.toFixed(2)), b.min, b.max);
    setPrefs((p) => ({ ...p, subScale: next }));
  };

  const setSubBottom = (val: number) => {
    const b = PLAYER_PREF_BOUNDS.subBottom;
    const next = writePrefNum(PLAYER_PREF_KEYS.subBottom, Math.round(val), b.min, b.max);
    setPrefs((p) => ({ ...p, subBottom: next }));
  };

  const resetAll = () => {
    writePrefBool(PLAYER_PREF_KEYS.autoNext, true);
    writePrefBool(PLAYER_PREF_KEYS.skipEnabled, true);
    writePrefBool(PLAYER_PREF_KEYS.autoSkip, false);
    writePrefBool(PLAYER_PREF_KEYS.formatBadge, true);
    writePrefNum(PLAYER_PREF_KEYS.subScale, PLAYER_PREF_BOUNDS.subScale.def, PLAYER_PREF_BOUNDS.subScale.min, PLAYER_PREF_BOUNDS.subScale.max);
    writePrefNum(PLAYER_PREF_KEYS.subBottom, PLAYER_PREF_BOUNDS.subBottom.def, PLAYER_PREF_BOUNDS.subBottom.min, PLAYER_PREF_BOUNDS.subBottom.max);
    DanmakuService.saveEnabled(true);
    setPrefs(loadPlayerWebPrefs());
    setDmOn(true);
    showAppToast("已恢复播放与字幕默认设置");
  };

  return (
    <div className="spg-section">
      <SettingsGroup
        title="播放行为"
        action={
          <button type="button" className="spg-link-btn" onClick={resetAll}>
            <IcoReset size={13} />
            恢复默认
          </button>
        }
      >
        <SettingsRow
          label="自动连播下一集"
          control={
            <SettingsSwitch
              ariaLabel="自动连播下一集"
              checked={prefs.autoNext}
              onChange={(v) => setBool("autoNext", v)}
            />
          }
        />
        <SettingsRow
          label="跳过片头片尾"
          control={
            <SettingsSwitch
              ariaLabel="跳过片头片尾"
              checked={prefs.skipEnabled}
              onChange={(v) => setBool("skipEnabled", v)}
            />
          }
        />
        {prefs.skipEnabled && (
          <SettingsRow
            label="自动执行跳过"
            control={
              <SettingsSwitch
                ariaLabel="自动执行跳过"
                checked={prefs.autoSkip}
                onChange={(v) => setBool("autoSkip", v)}
              />
            }
          />
        )}
        <SettingsRow
          label="片源格式角标"
          control={
            <SettingsSwitch
              ariaLabel="片源格式角标"
              checked={prefs.formatBadge}
              onChange={(v) => setBool("formatBadge", v)}
            />
          }
        />
      </SettingsGroup>

      <SettingsGroup title="弹幕与字幕">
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
          label="字幕字号缩放"
          stack
          control={
            <SettingsSlider
              ariaLabel="字幕字号缩放"
              value={prefs.subScale}
              min={PLAYER_PREF_BOUNDS.subScale.min}
              max={PLAYER_PREF_BOUNDS.subScale.max}
              step={PLAYER_PREF_BOUNDS.subScale.step}
              defaultValue={PLAYER_PREF_BOUNDS.subScale.def}
              format={(v) => `${Math.round(v * 100)}%`}
              onChange={setSubScale}
            />
          }
        />
        <SettingsRow
          label="字幕底部边距"
          stack
          control={
            <SettingsSlider
              ariaLabel="字幕底部边距"
              value={prefs.subBottom}
              min={PLAYER_PREF_BOUNDS.subBottom.min}
              max={PLAYER_PREF_BOUNDS.subBottom.max}
              step={PLAYER_PREF_BOUNDS.subBottom.step}
              defaultValue={PLAYER_PREF_BOUNDS.subBottom.def}
              format={(v) => `${Math.round(v)}%`}
              onChange={setSubBottom}
            />
          }
        />
      </SettingsGroup>
    </div>
  );
}
