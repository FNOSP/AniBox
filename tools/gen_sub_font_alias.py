#!/usr/bin/env python3
"""把随包 Noto Sans CJK 的简体中文字重导出为「思源黑体」族名，供 libass/DirectWrite 命中。

## 为什么需要这个脚本（[lc-2604]）

用户报障「字幕还是超级大个」——截图里一句台词占满半屏、白字粗描边。

根因链（全部实测确认，不是推断）：
1. `portable_config/fonts/` 里只有 `NotoSansCJK-Bold.ttc`，mpv 的 `--sub-fonts-dir`
   **默认是空**，该目录从未被加载（已在 mpv.conf 里补 `sub-fonts-dir=~~/fonts`）。
2. 补上之后字体文件确实加载了，但 ASS 里字幕组写的是**中文族名**「思源黑体」，
   而 TTC 内部 10 个字重的族名全是英文（`Noto Sans CJK SC` 等），
   DirectWrite 不做中英文族名互转 ⇒ libass 回退 `ArialMT`。
3. Arial 没有中文字形，libass 再退到系统字体，但**字宽/描边/间距仍按 Arial 的
   西文度量算** ⇒ 中文字被撑得很宽，加上 ASS 的 `\\bord` 描边放大 ⇒「巨字 + 粗黑边」。

实测对照（mpv `--msg-level=sub/ass=debug` 的 fontselect 输出）：
    修复前: (思源黑体, 400, 0) -> ArialMT,           0, ArialMT
    修复后: (思源黑体, 400, 0) -> Bold,              0, Bold

## 为什么用脚本而不是直接放二进制

导出的 TTF 有 17MB，不该进 git（`third_party/` 本来就在 .gitignore 里）。
本脚本在 `tools/stage-bundle-resources.mjs` 之前跑一次即可，产物落在 fonts/ 下，
之后打包会照常带上（`fonts` 在 portable_config 子目录白名单里）。

## 用法

    python tools/gen_sub_font_alias.py

幂等：产物已存在且比源 TTC 新就跳过。加 `--force` 强制重生成。
"""

import argparse
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FONTS = ROOT / "third_party" / "fntv-mpv" / "portable_config" / "fonts"
SRC_TTC = FONTS / "NotoSansCJK-Bold.ttc"
OUT = FONTS / "SourceHanSansSC-Bold-alias.ttf"

# 字幕组 ASS 里最常写的简体中文族名。都指向同一个字形（Noto Sans CJK SC Bold）。
# 注：一个 TTF 只能有一个族名，所以这里取最常见的「思源黑体」作为族名；
# 其它写法（方正准圆/微软雅黑等）在 Windows 上系统自带，无需别名。
FAMILY_ZH = "思源黑体"
# 简体中文在 TTC 里的序号（JP=0 KR=1 SC=2 TC=3 HK=4，实测确认）
SC_INDEX = 2


def set_name_record(name_table, name_id: int, zh: str, en: str) -> None:
    """覆盖指定 nameID 的所有记录：Windows(platformID=3) 写中文，其余写英文。

    不新增记录，只改已有 —— 多平台记录并存是 DirectWrite 正常工作的前提。
    """
    for rec in name_table.names:
        if rec.nameID != name_id:
            continue
        try:
            if rec.platformID == 3:
                rec.string = zh.encode("utf-16-be")
            elif rec.platformID in (0, 1):
                rec.string = en.encode("latin-1", "ignore")
        except Exception:
            # 个别记录的编码无法容纳中文时保留原值，不影响 Windows 平台命中
            pass


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--force", action="store_true", help="即使产物已最新也重新生成")
    args = ap.parse_args()

    if not SRC_TTC.exists():
        print(f"[gen-sub-font] 缺少源字体：{SRC_TTC}", file=sys.stderr)
        return 1

    if OUT.exists() and not args.force:
        if OUT.stat().st_mtime >= SRC_TTC.stat().st_mtime:
            print(f"[gen-sub-font] 已是最新，跳过：{OUT.name}")
            return 0

    try:
        from fontTools.ttLib import TTCollection, TTFont
    except ImportError:
        print(
            "[gen-sub-font] 需要 fontTools：python -m pip install fonttools",
            file=sys.stderr,
        )
        return 1

    ttc = TTCollection(str(SRC_TTC), lazy=False)
    if len(ttc.fonts) <= SC_INDEX:
        print(f"[gen-sub-font] TTC 内字体数不足（{len(ttc.fonts)}），布局与预期不同", file=sys.stderr)
        return 1

    font = ttc.fonts[SC_INDEX]
    name = font["name"]
    set_name_record(name, 1, FAMILY_ZH, "Source Han Sans SC")  # Font Family
    set_name_record(name, 16, FAMILY_ZH, "Source Han Sans SC")  # Typographic Family
    set_name_record(name, 4, f"{FAMILY_ZH} Bold", "Source Han Sans SC Bold")  # Full name
    set_name_record(name, 6, "SourceHanSansSC-Bold", "SourceHanSansSC-Bold")  # PostScript

    font.save(str(OUT))
    size_mb = OUT.stat().st_size / 1024 / 1024

    # 自检：族名必须真的变成中文，否则说明上面哪一步没生效
    chk = TTFont(str(OUT), lazy=False)
    got = ""
    for r in chk["name"].names:
        if r.nameID == 1 and r.platformID == 3:
            got = r.toUnicode()
            break
    if got != FAMILY_ZH:
        print(f"[gen-sub-font] 族名自检失败：期望「{FAMILY_ZH}」，实际「{got}」", file=sys.stderr)
        return 1

    print(f"[gen-sub-font] 已生成 {OUT.name}（{size_mb:.1f} MB），族名 = {got}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
