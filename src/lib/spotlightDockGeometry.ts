/**
 * 放映厅首屏「全屏沉浸态 ⇄ 下滚展开继续观看态」纯函数连续几何计算模块。
 *
 * 设计目标：
 *   1. 全程仅消费相对 `.sphot-stage-card` 的未变换基准布局盒（沿 offsetParent 链累加），
 *      100% 免疫中间容器 position: relative 与任意 CSS transform 污染；
 *   2. 两个操作按钮保持原始自然尺寸不动；
 *   3. 展开态下右侧「Logo → 12px → 剧集数据 → 16px → 双按钮」紧凑排布，
 *      左侧 2:3 封面以左下角为锚点自适应轻柔微缩至与右侧三段匹配高度，
 *      右侧同步贴近封面右缘并上下光学对称居中，彻底消除右侧大空位与上下错位。
 */

export interface LayoutBox {
  left: number;
  top: number;
  width: number;
  height: number;
}

export interface SpotlightDockInput {
  hasPoster: boolean;
  titleBox: LayoutBox;
  posterBox: LayoutBox | null;
  infoBox: LayoutBox;
  metaBox: LayoutBox | null;
  actionsBox: LayoutBox | null;
  isTextTitle: boolean;
}

export interface SpotlightDockVars {
  posterScale: number;
  logoDx: number;
  logoDy: number;
  logoScale: number;
  metaDx: number;
  metaDy: number;
  actionsDx: number;
  actionsDy: number;
  scrimShrink: number;
}

export const DEFAULT_DOCK_VARS: SpotlightDockVars = {
  posterScale: 0.92,
  logoDx: 164,
  logoDy: 148,
  logoScale: 0.88,
  metaDx: -12,
  metaDy: 118,
  actionsDx: -12,
  actionsDy: -8,
  scrimShrink: 0.36,
};

function clamp(v: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, v));
}

function round1(v: number): number {
  return Math.round(v * 10) / 10;
}

function round3(v: number): number {
  return Math.round(v * 1000) / 1000;
}

/** 计算展开态相对全屏态基准布局的精确 GPU 变换目标值（px / scale）。 */
export function computeSpotlightDockGeometry(input: SpotlightDockInput): SpotlightDockVars {
  const { hasPoster, titleBox, posterBox, infoBox, metaBox, actionsBox, isTextTitle } = input;

  const titleW = Math.max(1, titleBox.width);
  const titleH = Math.max(1, titleBox.height);
  const metaH = metaBox ? metaBox.height : 0;
  const actionsH = actionsBox ? actionsBox.height : 54;

  // 无海报或窄屏隐藏海报：按钮稳锚底边不动，简介柔隐后 Logo 与剧集数据整体平滑下沉贴近按钮
  if (!hasPoster || !posterBox || posterBox.height <= 0 || posterBox.width <= 0) {
    const metaBottom = metaBox ? metaBox.top + metaBox.height : titleBox.top + titleH;
    const actionsTop = actionsBox ? actionsBox.top : metaBottom + 16;
    const drop = Math.max(0, actionsTop - (metaBottom + 16));
    const totalH = Math.max(1, actionsTop + actionsH - titleBox.top);
    return {
      posterScale: 1,
      logoDx: 0,
      logoDy: round1(drop),
      logoScale: 1,
      metaDx: 0,
      metaDy: round1(drop),
      actionsDx: 0,
      actionsDy: 0,
      scrimShrink: round3(clamp(drop / totalH, 0, 0.36)),
    };
  }

  const posterLeft = posterBox.left;
  const posterTop = posterBox.top;
  const posterW = posterBox.width;
  const posterH = posterBox.height;
  const posterBottom = posterTop + posterH;
  const colGap = Math.max(18, infoBox.left - (posterLeft + posterW));
  const availW = Math.max(160, infoBox.width);

  // 右侧三段紧凑垂直节奏：Logo → 12px → 剧集数据 → 16px → 原尺寸双按钮（无任何大空位）
  const logoMetaGap = metaH > 0 ? 12 : 0;
  const metaActGap = 16;

  // 展开态 Logo 高度随封面高度自适应舒展（上限 138px，大屏下不再被死压矮）
  const maxDockedLogoH = Math.min(
    138,
    Math.max(64, posterH - metaH - actionsH - logoMetaGap - metaActGap - 12),
  );
  const maxDockedLogoW = availW;

  let rawScale = Math.min(1, maxDockedLogoW / titleW, maxDockedLogoH / titleH);
  if (isTextTitle) {
    rawScale = Math.min(rawScale, 0.84);
  }
  const logoScale = round3(clamp(rawScale, 0.45, 1));
  const dockedLogoH = titleH * logoScale;

  // 右侧三段紧凑总高
  const rightStackH = dockedLogoH + logoMetaGap + metaH + metaActGap + actionsH;

  // 左侧封面以左下角为锚点自适应轻柔微缩至与右侧三段匹配（上下各约 7px 光学余白，最低保底原高度 74%）
  const targetPosterH = clamp(rightStackH + 14, posterH * 0.74, posterH);
  const posterScale = round3(clamp(targetPosterH / posterH, 0.74, 1));
  const dockedPosterH = posterH * posterScale;
  const dockedPosterW = posterW * posterScale;
  const dockedPosterTop = posterBottom - dockedPosterH;

  // 封面缩窄多少，右侧三段同步往左贴近多少，保持封面与右侧间隙恒定不拉宽
  const dockedRightLeft = posterLeft + dockedPosterW + colGap;
  const infoShiftX = dockedRightLeft - infoBox.left;

  // 右侧三段相对缩放后的封面严格垂直对称居中（上留白 == 下留白）
  const extra = Math.max(0, dockedPosterH - rightStackH);
  const padTop = Math.round(extra * 0.5);

  const logoTargetTop = dockedPosterTop + padTop;
  const metaTargetTop = logoTargetTop + dockedLogoH + logoMetaGap;
  const actionsTargetTop = metaTargetTop + metaH + metaActGap;

  const logoDx = dockedRightLeft - titleBox.left;
  const logoDy = logoTargetTop - titleBox.top;
  const metaDy = metaBox ? metaTargetTop - metaBox.top : 0;
  const actionsDy = actionsBox ? actionsTargetTop - actionsBox.top : 0;

  // 柔糊浅托随上方大 Logo 滑落与封面微收同步收矮
  const totalH = Math.max(1, posterBottom - titleBox.top);
  const freedTop = Math.max(0, dockedPosterTop - titleBox.top);
  const scrimShrink = round3(clamp(freedTop / totalH, 0.14, 0.52));

  return {
    posterScale,
    logoDx: round1(logoDx),
    logoDy: round1(logoDy),
    logoScale,
    metaDx: round1(infoShiftX),
    metaDy: round1(metaDy),
    actionsDx: round1(infoShiftX),
    actionsDy: round1(actionsDy),
    scrimShrink,
  };
}

/** 将几何计算结果格式化为内联 CSS 自定义属性，供舞台节点与幽灵退场快照共用。 */
export function dockVarsToCss(vars: SpotlightDockVars): Record<string, string> {
  return {
    "--sphot-poster-scale": String(vars.posterScale),
    "--sphot-logo-dx": `${vars.logoDx}px`,
    "--sphot-logo-dy": `${vars.logoDy}px`,
    "--sphot-logo-scale": String(vars.logoScale),
    "--sphot-meta-dx": `${vars.metaDx}px`,
    "--sphot-meta-dy": `${vars.metaDy}px`,
    "--sphot-actions-dx": `${vars.actionsDx}px`,
    "--sphot-actions-dy": `${vars.actionsDy}px`,
    "--sphot-scrim-shrink": String(vars.scrimShrink),
  };
}
