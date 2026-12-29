/**
 * 放映厅首屏「全屏沉浸态 ⇄ 下滚展开继续观看态」纯函数连续几何计算模块。
 *
 * 设计目标：
 *   1. 全程仅消费未受 CSS transform 污染的基准布局盒（offsetLeft / offsetTop / offsetWidth / offsetHeight），
 *      确保在全屏态、过渡半途、展开态、轮播切页或窗口缩放任意时刻计算结果 100% 稳定，零反馈循环；
 *   2. 按钮保持原始自然尺寸不动；
 *   3. 展开态下将 Logo 沿平滑弧线缩放落入封面右侧顶部、剧集数据紧贴其下方，
 *      并与左侧 2:3 封面实现对称光学居中平衡，彻底消除 p=0.5 处的突兀跳变与重排闪烁。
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
  logoDx: number;
  logoDy: number;
  logoScale: number;
  metaDy: number;
  actionsDy: number;
  scrimShrink: number;
}

export const DEFAULT_DOCK_VARS: SpotlightDockVars = {
  logoDx: 176,
  logoDy: 132,
  logoScale: 0.78,
  metaDy: 96,
  actionsDy: -8,
  scrimShrink: 0.34,
};

function clamp(v: number, min: number, max: number): number {
  return Math.max(min, Math.min(max, v));
}

function round1(v: number): number {
  return Math.round(v * 10) / 10;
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
      logoDx: 0,
      logoDy: round1(drop),
      logoScale: 1,
      metaDy: round1(drop),
      actionsDy: 0,
      scrimShrink: round1(clamp(drop / totalH, 0, 0.36)),
    };
  }

  const posterTop = posterBox.top;
  const posterH = posterBox.height;
  const posterBottom = posterTop + posterH;
  const availW = Math.max(140, infoBox.width);

  // 右侧三段紧凑垂直节奏：Logo → 紧接剧集数据(10px) → 按钮(至少 16px)
  const logoMetaGap = metaH > 0 ? 10 : 0;
  const minMetaActGap = 16;

  // 展开态 Logo 高度温和收敛（既大气清晰，又与封面和原尺寸双按钮保持舒展平衡）
  const maxDockedLogoH = Math.min(
    108,
    Math.max(52, posterH - metaH - actionsH - logoMetaGap - minMetaActGap),
  );
  const maxDockedLogoW = availW;

  let rawScale = Math.min(1, maxDockedLogoW / titleW, maxDockedLogoH / titleH);
  if (isTextTitle) {
    rawScale = Math.min(rawScale, 0.82);
  }
  const logoScale = Math.round(clamp(rawScale, 0.4, 1) * 1000) / 1000;
  const dockedLogoH = titleH * logoScale;

  // 对称光学居中平衡：让左侧封面与右侧「Logo + 剧集数据 + 两个按钮」上下呼吸均匀，绝不散架
  const compactStackH = dockedLogoH + logoMetaGap + metaH + minMetaActGap + actionsH;
  const extra = posterH - compactStackH;
  const padTop = extra > 0 ? Math.round(extra * 0.42) : 0;
  const padBottom = extra > 0 ? Math.round(extra * 0.42) : 0;

  const logoDx = infoBox.left - titleBox.left;
  const logoDy = posterTop + padTop - titleBox.top;

  const metaTargetTop = posterTop + padTop + dockedLogoH + logoMetaGap;
  const metaDy = metaBox ? metaTargetTop - metaBox.top : 0;

  const actionsTargetBottom = posterBottom - padBottom;
  const actionsCurrentBottom = actionsBox ? actionsBox.top + actionsBox.height : posterBottom;
  const actionsDy = actionsBox ? actionsTargetBottom - actionsCurrentBottom : 0;

  // 柔糊浅托随上方大 Logo 滑落同步收矮，避免停泊后封面顶上方残留多余暗雾
  const totalH = Math.max(1, posterBottom - titleBox.top);
  const freedTop = Math.max(0, posterTop - titleBox.top);
  const scrimShrink = clamp(freedTop / totalH, 0.12, 0.44);

  return {
    logoDx: round1(logoDx),
    logoDy: round1(logoDy),
    logoScale,
    metaDy: round1(metaDy),
    actionsDy: round1(actionsDy),
    scrimShrink: Math.round(scrimShrink * 1000) / 1000,
  };
}

/** 将几何计算结果格式化为内联 CSS 自定义属性，供舞台节点与幽灵退场快照共用。 */
export function dockVarsToCss(vars: SpotlightDockVars): Record<string, string> {
  return {
    "--sphot-logo-dx": `${vars.logoDx}px`,
    "--sphot-logo-dy": `${vars.logoDy}px`,
    "--sphot-logo-scale": String(vars.logoScale),
    "--sphot-meta-dy": `${vars.metaDy}px`,
    "--sphot-actions-dy": `${vars.actionsDy}px`,
    "--sphot-scrim-shrink": String(vars.scrimShrink),
  };
}
