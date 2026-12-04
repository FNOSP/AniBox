/**
 * 放映厅首屏元信息芯片构建器（纯函数，无 UI 依赖）。
 *
 * 将 `heroMeta.ts` 的段列表映射为具语义角色的渲染芯片：
 *   - rating:      去除字符星号，由矢量星标与等宽数字呈现
 *   - status-live: 连载中 / 制作中 / 后期制作
 *   - status-done: 已完结 / 已上映 等稳定状态
 *   - genre:       题材或兜底类型
 *   - year:        年份
 *   - episodes:    集数文案（展示层消除中点「·」，改用空格分隔）
 */

import type { HeroMeta, HeroMetaSegment } from "./heroMeta";

const AIRING_STATUSES = new Set(["连载中", "制作中", "后期制作"]);

export type MetaChip = {
  key: string;
  text: string;
  role: "year" | "genre" | "status-live" | "status-done" | "episodes" | "rating";
};

export function buildMetaChips(meta: HeroMeta, segments: HeroMetaSegment[]): MetaChip[] {
  const chips: MetaChip[] = [];
  const genreSet = new Set(meta.genres ?? []);

  segments.forEach((seg, index) => {
    const raw = seg.text.trim();
    if (!raw) return;

    if (seg.kind === "rating") {
      const score = raw.replace(/^★\s*/, "").trim();
      if (score) {
        chips.push({ key: `rating-${index}`, text: score, role: "rating" });
      }
      return;
    }

    if (meta.year && raw === meta.year) {
      chips.push({ key: `year-${index}`, text: raw, role: "year" });
      return;
    }

    if (meta.status && raw === meta.status) {
      chips.push({
        key: `status-${index}`,
        text: raw,
        role: AIRING_STATUSES.has(raw) ? "status-live" : "status-done",
      });
      return;
    }

    if (meta.episodes && raw === meta.episodes) {
      const cleanEp = raw.replace(/\s*·\s*/g, " ");
      chips.push({ key: `ep-${index}`, text: cleanEp, role: "episodes" });
      return;
    }

    if (genreSet.has(raw) || (meta.kind && raw === meta.kind)) {
      chips.push({ key: `genre-${index}`, text: raw, role: "genre" });
      return;
    }

    chips.push({ key: `plain-${index}`, text: raw.replace(/\s*·\s*/g, " "), role: "episodes" });
  });

  return chips;
}
