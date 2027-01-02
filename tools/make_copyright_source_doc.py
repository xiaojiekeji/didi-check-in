#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成软著申报用的「源程序文档」PDF。

口径（中国版权保护中心）：
  * 前 30 页 + 后 30 页，共 60 页（源程序不足 60 页则全部提交）
  * 每页不少于 50 行（末页除外）
  * 页眉含软件全称与版本号，页码在页眉右侧
  * 代码连续，不跳行、不省略

用法：python3 tools/make_copyright_source_doc.py [输出 PDF 路径]
默认输出：../软著-充电签到助手V2.1-源程序.pdf（相对本脚本）
"""
import math
import os
import sys

from reportlab.lib.pagesizes import A4
from reportlab.pdfbase import pdfmetrics
from reportlab.pdfbase.ttfonts import TTFont
from reportlab.pdfgen import canvas

SOFT_NAME = "充电签到助手"
VERSION = "V2.1"
HEAD_PAGES = 30
TAIL_PAGES = 30
ROWS_PER_PAGE = 53
SIZE = 10.5          # 五号
LEADING = 13.5
LEFT = 60
RIGHT = 50
TOP_BASE = 780       # 正文首行基线
HEADER_BASE = 806
HEADER_RULE = 798

CJK_FONT = "SimSun"
MONO_FONT = "DejaVuMono"

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(HERE)
SRC = os.path.join(REPO, "app", "src")
DEFAULT_OUT = os.path.join(os.path.dirname(REPO), "软著-充电签到助手V2.1-源程序.pdf")


def register_fonts():
    pdfmetrics.registerFont(TTFont(CJK_FONT, "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc"))
    pdfmetrics.registerFont(TTFont(MONO_FONT,
                                   "/usr/share/fonts/truetype/dejavu/DejaVuSansMono.ttf"))


def is_wide(ch):
    o = ord(ch)
    return (0x2E80 <= o <= 0x9FFF) or (0xF900 <= o <= 0xFAFF) or (0xFF00 <= o <= 0xFFEF) \
        or (0x3000 <= o <= 0x303F)


def char_w(ch, cache={}):
    key = (ch, is_wide(ch))
    if key not in cache:
        font = CJK_FONT if is_wide(ch) else MONO_FONT
        cache[key] = pdfmetrics.stringWidth(ch, font, SIZE)
    return cache[key]


def text_w(s):
    return sum(char_w(c) for c in s)


def wrap(line, avail, indent="    "):
    """按真实字体宽度折行，续行缩进 4 空格。返回物理行列表。"""
    if line == "":
        return [""]
    out = []
    cur = line[0]
    for ch in line[1:]:
        if text_w(cur + ch) > avail:
            out.append(cur)
            cur = indent + ch
        else:
            cur += ch
    out.append(cur)
    return out


def draw_mixed(c, x, y, s):
    """ASCII 用等宽体、中文用宋体，逐字符推进。"""
    for ch in s:
        font = CJK_FONT if is_wide(ch) else MONO_FONT
        c.setFont(font, SIZE)
        c.drawString(x, y, ch)
        x += char_w(ch)


def collect_rows(avail):
    files = []
    for root, _dirs, names in os.walk(SRC):
        for n in sorted(names):
            if n.endswith(".java"):
                files.append(os.path.join(root, n))
    files.sort()
    rows = []
    for path in files:
        rel = os.path.relpath(path, REPO).replace(os.sep, "/")
        head = "// ==== " + rel + " "
        while text_w(head + "=") <= avail:
            head += "="
        rows.append(head)
        with open(path, encoding="utf-8", errors="replace") as f:
            for line in f.read().split("\n"):
                rows.extend(wrap(line.replace("\t", "    "), avail))
    return files, rows


def build(out_path):
    register_fonts()
    base_avail = A4[0] - LEFT - RIGHT
    # 微调折行宽度，让整份文档的末页也满足「不少于 50 行」
    best = None
    for delta in [0, -3, 3, -6, 6, -10, 10, -14, 14, -18, 18, -24, 24, -30, 30]:
        avail = base_avail + delta
        files, rows = collect_rows(avail)
        pages_total = math.ceil(len(rows) / ROWS_PER_PAGE)
        last = len(rows) - (pages_total - 1) * ROWS_PER_PAGE
        ok = last >= 50 or last == ROWS_PER_PAGE
        cand = (ok, -abs(delta), delta, avail, files, rows, pages_total, last)
        if ok:
            best = cand
            break
        if best is None or (cand[0], cand[1]) > (best[0], best[1]):
            best = cand
    _ok, _score, delta, avail, files, rows, total_pages, last_rows = best
    if total_pages <= HEAD_PAGES + TAIL_PAGES:
        pages = [rows[i * ROWS_PER_PAGE:(i + 1) * ROWS_PER_PAGE] for i in range(total_pages)]
    else:
        head = [rows[i * ROWS_PER_PAGE:(i + 1) * ROWS_PER_PAGE] for i in range(HEAD_PAGES)]
        start = (total_pages - TAIL_PAGES) * ROWS_PER_PAGE
        tail = [rows[i * ROWS_PER_PAGE:(i + 1) * ROWS_PER_PAGE]
                for i in range(total_pages - TAIL_PAGES, total_pages)]
        pages = head + tail

    c = canvas.Canvas(out_path, pagesize=A4)
    c.setTitle("%s %s 源程序" % (SOFT_NAME, VERSION))
    c.setAuthor("xiaojiekeji")
    total = len(pages)
    for idx, page_rows in enumerate(pages, 1):
        # 页眉：左软件全称+版本号，右页码
        c.setFont(CJK_FONT, 10.5)
        c.drawString(LEFT, HEADER_BASE, "%s %s　源程序" % (SOFT_NAME, VERSION))
        right = "第 %d 页 / 共 %d 页" % (idx, total)
        c.drawString(A4[0] - RIGHT - pdfmetrics.stringWidth(right, CJK_FONT, 10.5), HEADER_BASE, right)
        c.setLineWidth(0.5)
        c.line(LEFT, HEADER_RULE, A4[0] - RIGHT, HEADER_RULE)

        y = TOP_BASE
        for row in page_rows:
            draw_mixed(c, LEFT, y, row)
            y -= LEADING
        c.showPage()
    c.save()

    return dict(files=len(files), lines=sum(1 for _ in rows), raw_pages=total_pages,
                pages=total, last_page_rows=last_rows, out=out_path)


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else DEFAULT_OUT
    info = build(out)
    print("源码文件 %(files)d 个；折行后 %(lines)d 行；完整排版 %(raw_pages)d 页；"
          "输出 %(pages)d 页（末页 %(last_page_rows)d 行）" % info)
    print("→ " + info["out"])
