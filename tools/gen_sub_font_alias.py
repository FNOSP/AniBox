#!/usr/bin/env python3
"""将随包 19MB 中日韩全量 NotoSansCJK-Bold.ttc 瘦身为单份共享字形多族名 TTC（~3~5 MB）。

## 背景与收益

原方案（lc-2604）把 `NotoSansCJK-Bold.ttc`（19.12 MB，含 JP/KR/SC/TC/HK 10 个子字体与
65,535 全量 CJK 字形）另存了一份完整的 `SourceHanSansSC-Bold-alias.ttf`（16.21 MB），
两份字体合计占 **35.34 MB**。

本脚本改为两步合治：
1. **精准子集化**：从母版提取简体中文子字体（`SC_INDEX = 2`），剔除 11,172 个韩文音节与
   数万极少见的生僻古汉字，保留全部常用简体（GB2312 全量 6,763 字 + 影视高频补充字）、
   常用繁体（Big5 一级 5,401 字）、日文平/片假名与常用一级汉字（JIS 一级 2,965 字），
   以及完整拉丁/数字/标点/符号，总字形数压至 ~1 万字（极罕见生僻字仍由 Windows DirectWrite
   自动回退系统字体补齐，无豆腐块）。
2. **单份 TTC 共享字形多族名**：基于这一份子集字形，生成 4 个共享同一份 `CFF ` / `cmap` /
   `hmtx` 二进制表（`TTCollection.save` 自动按表字节去重共享）的子字体，一次覆盖：
   - `Noto Sans CJK SC`（mpv 菜单 `menu.lua`、OSD、英文族名 ASS）
   - `Noto Sans Mono CJK SC`（`uosc.conf` 弹幕搜索/源管理菜单）
   - `思源黑体`（字幕组中文族名 ASS，杜绝回退 Arial 巨字）
   - `Source Han Sans SC`（字幕组英文思源族名 ASS）

产物输出到 `portable_config/fonts/AniBox-CJK-Bold.ttc`（~3–5 MB）；打包阶段由
`tools/stage-bundle-resources.mjs` 仅收入本产物、跳过原始 `NotoSansCJK-Bold.ttc`
与旧别名 `SourceHanSansSC-Bold-alias.ttf`，单包净减约 **30 MB**。

## 用法

    python tools/gen_sub_font_alias.py           # 幂等：产物比母版新则跳过
    python tools/gen_sub_font_alias.py --force   # 强制重新生成
"""

from __future__ import annotations

import argparse
import io
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FONTS = ROOT / "third_party" / "fntv-mpv" / "portable_config" / "fonts"
SRC_TTC = FONTS / "NotoSansCJK-Bold.ttc"
OUT_TTC = FONTS / "AniBox-CJK-Bold.ttc"

# 简体中文在母版 NotoSansCJK-Bold.ttc 里的序号（JP=0 KR=1 SC=2 TC=3 HK=4）
SC_INDEX = 2

# 共享同一份子集字形轮廓的 4 个族名条目：(Windows platformID=3 族名, 英文/PostScript 族名, PostScript 全名)
SHARED_FAMILIES = [
    ("Noto Sans CJK SC", "Noto Sans CJK SC", "NotoSansCJKsc-Bold"),
    ("Noto Sans Mono CJK SC", "Noto Sans Mono CJK SC", "NotoSansMonoCJKsc-Bold"),
    ("思源黑体", "Source Han Sans SC", "SourceHanSansSC-Bold"),
    ("Source Han Sans SC", "Source Han Sans SC", "SourceHanSansSC-Bold"),
]

# GB2312 外常见影视/番剧人名、拟声词与现代高频用字补充
EXTRA_CJK_CHARS = (
    "啰哒欸喵呐喔嗯哦嗨咯呗咧咦嗷噜嘭哔咔唔诶咩蹭撩尬怼氪宅萌"
    "喆镕曦岚瑾琪瑶璇玥宸轩昊烨煜晟睿翊霖霆霄霁汐渊渺澄澈澜溟潇沐涵沁洛漓"
    "胧绯绛绮绫绡缈璃琥珀琉璀璨瑛璎珞琬琰琳琅琛琢瑜瑾瑶"
    "妳佢啲嘢唔嘅咗喺咁畀睇講說點樣係冇嚟嗰度嘅"
    "・ー々〆〇「」『』【】〈〉《》〔〕〖〗〘〙〝〞〟～—…·•●○◆◇■□▲△★☆♪♫♬♡♥"
)


def build_keep_unicodes() -> set[int]:
    """用 Python 标准库编码表构造精确的「简中 + 常用繁中 + 日文假名/一级汉字 + 符号拉丁」集合。"""
    cps: set[int] = set()

    # 1. 拉丁、标点、数字、常用符号、日文平/片假名、全角字符
    ranges = [
        (0x0020, 0x024F),  # Basic Latin + Latin-1 + Latin Extended-A/B
        (0x0370, 0x03FF),  # 希腊字母（常见番名/数学符号 α β γ Ω 等）
        (0x0400, 0x045F),  # 基础西里尔字母
        (0x2000, 0x206F),  # 通用标点（省略号、破折号、引号等）
        (0x20A0, 0x20CF),  # 货币符号（¥ € 等）
        (0x2100, 0x218F),  # 罗马数字、字母符号（℃ ™ 等）
        (0x2190, 0x21FF),  # 箭头
        (0x2200, 0x22FF),  # 数学运算符
        (0x2460, 0x24FF),  # 带圈数字 ①②③…
        (0x2500, 0x26FF),  # 制表符、几何图形、常用杂项符号（★♪♥）
        (0x3000, 0x303F),  # CJK 标点与符号
        (0x3040, 0x30FF),  # 日文平假名 + 片假名
        (0x31F0, 0x31FF),  # 片假名语音扩展
        (0x3200, 0x33FF),  # 带圈 CJK 字符与单位
        (0xFE10, 0xFE6F),  # 竖排标点与小写变体
        (0xFF00, 0xFFEF),  # 全角 ASCII 与半角片假名
    ]
    for lo, hi in ranges:
        cps.update(range(lo, hi + 1))

    # 2. GB2312 全部 6,763 个简体汉字 + 标点符号（0xA1A1..0xF7FE）
    for lead in range(0xA1, 0xF8):
        for trail in range(0xA1, 0xFF):
            try:
                ch = bytes([lead, trail]).decode("gb2312")
                if len(ch) == 1:
                    cps.add(ord(ch))
            except UnicodeDecodeError:
                pass

    # 3. Big5 一级常用繁体汉字（5,401 字，覆盖港台繁中字幕）
    for lead in range(0xA4, 0xC7):
        for trail in list(range(0x40, 0x7F)) + list(range(0xA1, 0xFF)):
            if lead == 0xC6 and trail > 0x7E:
                continue
            try:
                ch = bytes([lead, trail]).decode("big5")
                if len(ch) == 1:
                    cps.add(ord(ch))
            except UnicodeDecodeError:
                pass

    # 4. JIS X 0208 一级常用日文汉字（2,965 字，覆盖番剧标题与日文字幕）
    for lead in range(0x88, 0x99):
        for trail in list(range(0x40, 0x7F)) + list(range(0x80, 0xFD)):
            if lead == 0x88 and trail < 0x9F:
                continue
            if lead == 0x98 and trail > 0x72:
                continue
            try:
                ch = bytes([lead, trail]).decode("shift_jis")
                if len(ch) == 1:
                    cps.add(ord(ch))
            except UnicodeDecodeError:
                pass

    # 5. 补充高频影视/番剧用字
    for ch in EXTRA_CJK_CHARS:
        cps.add(ord(ch))

    return cps


def set_name_record(name_table, name_id: int, win_val: str, mac_val: str) -> None:
    """覆盖指定 nameID 的记录：Windows(platformID=3) 写目标族名，其余写英文/ASCII 兜底。"""
    for rec in name_table.names:
        if rec.nameID != name_id:
            continue
        try:
            if rec.platformID == 3:
                rec.string = win_val.encode("utf-16-be")
            elif rec.platformID in (0, 1):
                rec.string = mac_val.encode("latin-1", "ignore")
        except Exception:
            pass


def clone_with_family(base_bytes: bytes, win_family: str, en_family: str, ps_name: str):
    """基于同一份已子集化字体的二进制副本仅替换 name 表族名，保持 CFF/cmap/hmtx 字节 100% 一致以便 TTC 共享。"""
    from fontTools.ttLib import TTFont

    f = TTFont(io.BytesIO(base_bytes), lazy=False)
    name = f["name"]
    set_name_record(name, 1, win_family, en_family)
    set_name_record(name, 16, win_family, en_family)
    set_name_record(name, 4, f"{win_family} Bold", f"{en_family} Bold")
    set_name_record(name, 6, ps_name, ps_name)
    return f


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--force", action="store_true", help="即使产物已最新也重新生成")
    args = ap.parse_args()

    if not SRC_TTC.exists():
        print(f"[gen-sub-font] 缺少母版字体：{SRC_TTC}", file=sys.stderr)
        return 1

    if OUT_TTC.exists() and not args.force:
        if OUT_TTC.stat().st_mtime >= SRC_TTC.stat().st_mtime:
            print(f"[gen-sub-font] 已是最新，跳过：{OUT_TTC.name}（{OUT_TTC.stat().st_size / 1024 / 1024:.2f} MB）")
            return 0

    try:
        from fontTools import subset
        from fontTools.ttLib import TTCollection
    except ImportError:
        print(
            "[gen-sub-font] 需要 fontTools：python -m pip install fonttools",
            file=sys.stderr,
        )
        return 1

    ttc_src = TTCollection(str(SRC_TTC), lazy=False)
    if len(ttc_src.fonts) <= SC_INDEX:
        print(f"[gen-sub-font] TTC 内字体数不足（{len(ttc_src.fonts)}），布局与预期不同", file=sys.stderr)
        return 1

    base_font = ttc_src.fonts[SC_INDEX]
    keep_unicodes = build_keep_unicodes()

    opts = subset.Options()
    # 保留完整排版特性（含竖排标点/字距等）与全部 name 表，避免破坏 DirectWrite 匹配与 ASS 排版
    opts.layout_features = ["*"]
    opts.name_IDs = ["*"]
    opts.name_languages = ["*"]
    opts.name_legacy = True
    opts.notdef_outline = True
    opts.recommended_glyphs = True
    # 不做 subroutine 拆解重压过慢，保留原 CFF 子程序加速构建并维持紧凑体积
    opts.desubroutinize = False

    subsetter = subset.Subsetter(options=opts)
    subsetter.populate(unicodes=keep_unicodes)
    subsetter.subset(base_font)

    # 先把子集后的底板序列化进内存一次，再生成 4 个共享同一份字形表的子字体
    buf = io.BytesIO()
    base_font.save(buf)
    base_bytes = buf.getvalue()
    glyph_count = base_font["maxp"].numGlyphs

    out_col = TTCollection()
    for win_fam, en_fam, ps_name in SHARED_FAMILIES:
        out_col.fonts.append(clone_with_family(base_bytes, win_fam, en_fam, ps_name))

    tmp = OUT_TTC.with_suffix(".ttc.tmp")
    out_col.save(str(tmp), shareTables=True)
    tmp.replace(OUT_TTC)

    # 自检：重新打开产物核对 4 个子字体族名全部命中、且大小合理（验证共享表生效，绝不是 4 倍拷贝）
    chk = TTCollection(str(OUT_TTC), lazy=True)
    got_families = []
    for f in chk.fonts:
        fam = ""
        for r in f["name"].names:
            if r.nameID == 1 and r.platformID == 3:
                fam = r.toUnicode()
                break
        got_families.append(fam)
    want_families = [x[0] for x in SHARED_FAMILIES]
    if got_families != want_families:
        print(
            f"[gen-sub-font] 族名自检失败：期望 {want_families}，实际 {got_families}",
            file=sys.stderr,
        )
        return 1

    size_mb = OUT_TTC.stat().st_size / 1024 / 1024
    single_mb = len(base_bytes) / 1024 / 1024
    if size_mb > single_mb * 1.35:
        print(
            f"[gen-sub-font] 警告：TTC 体积（{size_mb:.2f} MB）远大于单字板（{single_mb:.2f} MB），表共享可能未生效",
            file=sys.stderr,
        )
        return 1

    print(
        f"[gen-sub-font] 已生成 {OUT_TTC.name}：{size_mb:.2f} MB"
        f"（单字板 {single_mb:.2f} MB，{glyph_count} 字形，共享 {len(got_families)} 族名={got_families}）"
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
