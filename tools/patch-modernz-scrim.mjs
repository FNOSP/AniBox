#!/usr/bin/env node
/**
 * [lc-2659] 构建期补丁：给上游 modernz.lua 的 clear（透明悬浮）皮肤添加
 * 「上下平滑渐隐柔糊暗角（Smooth Scrim）」+ 亮画面下易隐身的次级时长/未播轨道对比修正。
 *
 * 根因：clear 皮肤下 glass_panel 直接早退（不画底板），顶栏返回/标题/窗控与底栏进度条/
 * 时间/按钮全是纯白（\bord0\shad0）浮在画面上，亮天空/雪地/OP 白屏下几乎零对比度。
 * 实测加暗角后又暴露两个次级对比隐患：
 *   - 右侧总时长（glass_time_muted，默认 #AEB7C4 灰蓝）与纯白画面上的暗角灰接近，对比度仅 ~1.1:1；
 *   - 未播进度条轨道（#999999 50% 灰）在暗角灰上接近同色相融，改为 35% 半透纯白后亮暗通吃。
 *
 * 为什么用 3~4 层带 \blur 的黑矩形叠层：
 *   - 对比 lc-2180 的 14 条硬矩形：硬边会在相邻阶梯处产生明显「一条一条线」的马赫带断层；
 *     高斯模糊边缘（\blur12~26）天生是无穷光滑 S 曲线，实测相邻像素最大步进 <=3/255，彻底无断层。
 *   - 对比 lc-2179 的文字描边/图标硬投影：零描边、零重影，保持纯白控件本身的利落观感。
 *   - 对比 GLSL OUTPUT shader：零 shader 侵入，不触发个别显卡偏色，不与 fntv_shader 冲突，
 *     且覆盖窗口黑边/竖屏/旋转视频全幅。
 *   - 原生挂在 layout group（top / bottom）下层（layer 6），60fps 自动同步顶栏/底栏各自淡入淡出。
 *
 * 纪律（踩过的坑）：
 *   ① 绝不新增文件级 local —— modernz.lua 的 main chunk 已顶到 LuaJIT 200 local 上限。
 *   ② 用行级定位 + 唯一性校验，幂等；上游结构变化时报错退出而非静默跳过。
 *   ③ third_party/ 不入库，由 stage-bundle-resources.mjs 在构建期重新打补丁。
 */
import fs from "node:fs";
import path from "node:path";
import url from "node:url";

const root = path.resolve(path.dirname(url.fileURLToPath(import.meta.url)), "..");
const target = path.join(
  root,
  "third_party",
  "fntv-mpv",
  "portable_config",
  "scripts",
  "modernz.lua"
);

export function applyPatchToText(text) {
  if (text.includes("[lc-2659]")) {
    return { changed: false, text };
  }

  const crlf = text.includes("\r\n");
  const EOL = crlf ? "\r\n" : "\n";
  const lines = text.split(EOL);

  // ── 1) glass_panel：clear 皮肤上下平滑渐隐柔糊暗角 ────────────────────────
  const fnIdx = lines.findIndex((l) =>
    l.includes("local function glass_panel(name, x, y, w, h, r, group)")
  );
  if (fnIdx < 0) {
    throw new Error("找不到 glass_panel 函数定义，上游结构可能已变化");
  }

  let clearIdx = -1;
  for (let i = fnIdx + 1; i < Math.min(lines.length, fnIdx + 14); i++) {
    if (lines[i].trim() === "if MODERNZ_SKIN_CLEAR then return end") {
      clearIdx = i;
      break;
    }
  }
  if (clearIdx < 0) {
    throw new Error("在 glass_panel 内找不到预期的 if MODERNZ_SKIN_CLEAR then return end");
  }

  // 全部用函数内 local，绝不新增任何文件级 local
  const scrimBlock = [
    "    if MODERNZ_SKIN_CLEAR then",
    "        -- [lc-2659] 透明悬浮：上下渐隐柔糊暗角（Smooth Scrim），解决纯白控件在亮画面下看不清。",
    "        -- 3~4 层带 \\blur 的黑矩形叠层替代硬边矩形（消除一条条横线），零描边/零阴影/零 shader 侵入，",
    "        -- 原生挂入 layout group（top/bottom），60fps 自动同步顶栏/底栏各自淡入淡出。",
    "        -- 左右与外沿各外扩 72 逻辑像素，防止高斯模糊把屏外透明区卷进四角漏白。",
    "        local W, H = osc_param.playresx, osc_param.playresy",
    "        local pad = 72",
    "        local function scrim(suffix, sy, sh, blur, alpha)",
    '            new_element(name .. suffix, "box")',
    "            local slo = add_layout(name .. suffix)",
    "            slo.geometry = {x = -pad, y = sy, an = 7, w = W + pad * 2, h = sh}",
    "            slo.layer = 6",
    "            slo.group = group",
    "            slo.box.radius = 0",
    '            slo.style = string.format("{\\\\blur%d\\\\bord0\\\\shad0\\\\1c&H000000&}", blur)',
    "            slo.alpha[1] = alpha",
    "        end",
    '        if group == "bottom" and name == "panel" then',
    "            -- 底部 4 层柔糊叠加：进度条行约 43% 黑、按钮行约 56% 黑、底边约 62% 黑，向上柔和归零",
    "            local span = math.max(70, H - y)",
    "            local layers = {",
    "                {y - 44,          26, 0xCF},",
    "                {y - 10,          22, 0xC6},",
    "                {y + span * 0.36, 18, 0xC0},",
    "                {y + span * 0.72, 14, 0xC4},",
    "            }",
    "            for i, L in ipairs(layers) do",
    "                local sy = L[1]",
    '                scrim("_scrim" .. i, sy, (H + pad) - sy, L[2], L[3])',
    "            end",
    '        elseif group == "top" and name == "wc_title_panel" then',
    "            -- 顶部 3 层柔糊叠加：顶栏中心约 48% 黑、顶边约 56% 黑，y>105 归零不碰状态胶囊",
    "            local top_span = math.max(36, y + h)",
    "            local layers = {",
    "                {top_span + 32,   22, 0xD0},",
    "                {top_span + 8,    18, 0xBA},",
    "                {top_span * 0.52, 12, 0xBC},",
    "            }",
    "            for i, L in ipairs(layers) do",
    "                local y2 = L[1]",
    '                scrim("_scrim" .. i, -pad, y2 + pad, L[2], L[3])',
    "            end",
    "        end",
    "        return",
    "    end",
  ];
  lines.splice(clearIdx, 1, ...scrimBlock);

  // ── 2) glass_time_muted / glass_chapter：clear 下用 92% 柔白替代发灰的 muted 色 ──
  // 原因：muted_text_color (#AEB7C4) 在纯白画面+暗角灰底上对比度仅 ~1.1:1，几乎隐身；
  // clear 下改为柔和亮白 #EBF0F5（ASS BGR = F5F0EB），保留与纯白主时间的主次区分且亮暗通吃。
  const mutedChapterIdx = lines.findIndex((l) =>
    l.includes('glass_chapter = "{\\\\bord0\\\\shad0\\\\1c&H" .. osc_color_convert(user_opts.muted_text_color)')
  );
  const mutedTimeIdx = lines.findIndex((l) =>
    l.includes('glass_time_muted = "{\\\\bord0\\\\shad0\\\\1c&H" .. osc_color_convert(user_opts.muted_text_color)')
  );
  if (mutedChapterIdx < 0 || mutedTimeIdx < 0) {
    throw new Error("找不到 glass_chapter 或 glass_time_muted 样式定义，上游结构可能已变化");
  }
  lines[mutedChapterIdx] =
    '        glass_chapter = "{\\\\bord0\\\\shad0\\\\1c&H" .. (MODERNZ_SKIN_CLEAR and "F5F0EB" or osc_color_convert(user_opts.muted_text_color)) .. "&\\\\fs" .. user_opts.chapter_title_font_size .. "\\\\q2\\\\fn" .. ui_font.regular .. "}",';
  lines[mutedTimeIdx] =
    '        glass_time_muted = "{\\\\bord0\\\\shad0\\\\1c&H" .. (MODERNZ_SKIN_CLEAR and "F5F0EB" or osc_color_convert(user_opts.muted_text_color)) .. "&\\\\fs" .. user_opts.time_font_size .. "\\\\fn" .. ui_font.medium .. ui_font.medium_b .. "}",';

  // ── 3) 未播进度条轨道（gap 模式）：clear 下用 35% 半透纯白替代 50% 灰 ──
  // 原因：#999999 50% 灰叠在暗角灰底上同色相融，纯白 35% 半透在纯白+暗角与纯黑夜景下都清晰。
  const gapIdx = lines.findIndex(
    (l, i) =>
      l.trim() === "local bg_alpha = 128" &&
      i > 0 &&
      lines[i - 2] &&
      lines[i - 2].includes('slider_lo.nibbles_style == "gap"')
  );
  if (gapIdx < 0) {
    throw new Error("找不到 draw_seekbar_nibbles 的 gap 未播轨道定义，上游结构可能已变化");
  }
  const colorLineIdx = gapIdx + 4;
  if (
    !lines[colorLineIdx] ||
    !lines[colorLineIdx].includes("osc_color_convert(user_opts.seekbarbg_color)")
  ) {
    throw new Error("gap 未播轨道颜色行位置不符，上游结构可能已变化");
  }
  lines[gapIdx] = "        local bg_alpha = MODERNZ_SKIN_CLEAR and 166 or 128";
  lines[colorLineIdx] =
    '        elem_ass:append("{\\\\blur0\\\\bord0\\\\1c&H" .. (MODERNZ_SKIN_CLEAR and "FFFFFF" or osc_color_convert(user_opts.seekbarbg_color)) .. "&}")';

  return { changed: true, text: lines.join(EOL) };
}

// 仅在作为 CLI 直接执行时操作磁盘（便于测试脚本 import applyPatchToText）
const isMain =
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(url.fileURLToPath(import.meta.url));

if (isMain) {
  if (!fs.existsSync(target)) {
    console.log(`[patch-modernz-scrim] 目标不存在，跳过：${target}`);
    process.exit(0);
  }
  const orig = fs.readFileSync(target, "utf8");
  let res;
  try {
    res = applyPatchToText(orig);
  } catch (err) {
    console.error(`[patch-modernz-scrim] ${err.message}`);
    process.exit(1);
  }
  if (!res.changed) {
    console.log("[patch-modernz-scrim] 已含 lc-2659 柔糊暗角，跳过");
    process.exit(0);
  }
  fs.writeFileSync(target, res.text, "utf8");
  console.log(`[patch-modernz-scrim] 已修复：${path.relative(root, target)}（lc-2659）`);
}
