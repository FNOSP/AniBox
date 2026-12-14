/** 赞助支持弹窗常量配置（爱发电入口 + 微信赞赏码） */
export const SIDEBAR_BRAND_TITLE = "Design by 彩奈";
export const SIDEBAR_SPONSOR_HINT = "赞助支持与赞赏码";
export const SPONSOR_TITLE = "赞助支持";
export const AFDIAN_URL = "https://ifdian.net/a/anibox";
export const AFDIAN_HOST_DISPLAY = "ifdian.net/a/anibox";
export const AFDIAN_TITLE = "爱发电";
export const AFDIAN_ACTION_LABEL = "前往爱发电";
export const WECHAT_TITLE = "微信赞赏";
export const WECHAT_HINT = "微信扫一扫";
/** 与 CSS 退场动画时长（200ms）严格对齐 */
export const SPONSOR_CLOSE_MS = 200;

export type SponsorEntry = {
  name: string;
};

export const SPONSOR_LIST_TITLE = "赞赏致谢";
/** 赞助支持者名单（后续新增直接在此追加） */
export const SPONSOR_LIST: readonly SponsorEntry[] = [
  { name: "Frost October" },
  { name: "鸣蜩" },
];
