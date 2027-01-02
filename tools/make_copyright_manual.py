#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成软著申报用的「软件说明书」DOCX（再用 LibreOffice 转 PDF）。

用法：python3 tools/make_copyright_manual.py
输出：../软著-充电签到助手V2.1-说明书.docx
"""
import os
import sys

from docx import Document
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml.ns import qn
from docx.shared import Pt, Cm

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(HERE)
OUT = os.path.join(os.path.dirname(REPO), "软著-充电签到助手V2.1-说明书.docx")

NAME = "充电签到助手"
VER = "V2.1"
OWNER = "xiaojiekeji"


def set_cn_font(run, name="宋体", size=None, bold=None):
    run.font.name = name
    run._element.rPr.rFonts.set(qn("w:eastAsia"), name)
    if size:
        run.font.size = Pt(size)
    if bold is not None:
        run.bold = bold


def init_doc():
    doc = Document()
    sec = doc.sections[0]
    sec.page_width = Cm(21.0)
    sec.page_height = Cm(29.7)
    sec.left_margin = Cm(2.8)
    sec.right_margin = Cm(2.4)
    sec.top_margin = Cm(2.5)
    sec.bottom_margin = Cm(2.3)

    normal = doc.styles["Normal"]
    normal.font.name = "宋体"
    normal.font.size = Pt(10.5)
    normal.element.rPr.rFonts.set(qn("w:eastAsia"), "宋体")
    normal.paragraph_format.line_spacing = 1.4
    normal.paragraph_format.space_after = Pt(3)
    return doc


def h1(doc, text):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(14)
    p.paragraph_format.space_after = Pt(6)
    set_cn_font(p.add_run(text), "黑体", 14, True)
    return p


def h2(doc, text):
    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(8)
    p.paragraph_format.space_after = Pt(4)
    set_cn_font(p.add_run(text), "黑体", 11.5, True)
    return p


def para(doc, text, indent=True, size=10.5):
    p = doc.add_paragraph()
    if indent:
        p.paragraph_format.first_line_indent = Pt(21)
    set_cn_font(p.add_run(text), "宋体", size)
    return p


def item(doc, text):
    p = doc.add_paragraph()
    p.paragraph_format.left_indent = Pt(21)
    p.paragraph_format.first_line_indent = Pt(-10.5)
    set_cn_font(p.add_run("· " + text), "宋体", 10.5)
    return p


def table(doc, header, rows, widths=None):
    t = doc.add_table(rows=1, cols=len(header))
    t.style = "Table Grid"
    for i, h in enumerate(header):
        cell = t.rows[0].cells[i]
        cell.text = ""
        set_cn_font(cell.paragraphs[0].add_run(h), "黑体", 9.5, True)
    for r in rows:
        cells = t.add_row().cells
        for i, v in enumerate(r):
            cells[i].text = ""
            set_cn_font(cells[i].paragraphs[0].add_run(str(v)), "宋体", 9.5)
    return t


def build():
    doc = init_doc()

    # ---------------- 封面 ----------------
    for _ in range(4):
        doc.add_paragraph()
    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    set_cn_font(p.add_run("%s 软件说明书" % NAME), "黑体", 26, True)

    p = doc.add_paragraph()
    p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    set_cn_font(p.add_run("版本号：%s" % VER), "宋体", 14)

    for _ in range(6):
        doc.add_paragraph()

    info = [("软件全称", "%s软件" % NAME),
            ("软件简称", NAME),
            ("版本号", VER),
            ("著作权人", OWNER),
            ("编程语言", "Java"),
            ("文档类型", "软件说明书（软著申报用）")]
    for k, v in info:
        p = doc.add_paragraph()
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        set_cn_font(p.add_run("%s：%s" % (k, v)), "宋体", 11.5)
    doc.add_page_break()

    # ---------------- 目录 ----------------
    h1(doc, "目　录")
    toc = [
        "1　软件概述", "2　运行环境", "3　安装、权限与激活", "4　主要功能",
        "5　操作说明", "6　关键技术说明", "7　异常处理与常见问题",
        "8　数据与隐私", "9　版本与维护",
    ]
    for t in toc:
        p = doc.add_paragraph()
        p.paragraph_format.left_indent = Pt(14)
        set_cn_font(p.add_run(t), "宋体", 11)
    doc.add_page_break()

    # ---------------- 1 ----------------
    h1(doc, "1　软件概述")
    para(doc, "%s（版本 %s，以下简称本软件）是一款运行在 Android 手机上的生活服务类工具软件。"
              "它通过系统无障碍服务，在用户自己的手机上按一条固定的、可核对的链路，"
              "自动完成「滴滴出行 · 小桔充电」每日签到并领取签到优惠券，"
              "把原本每天十几次点击、翻找页面的重复劳动压缩成一次「开始签到」。" % (NAME, VER))
    para(doc, "本软件全部逻辑在本机完成：不抓网络包、不调用被操作应用的接口、不上传用户数据，"
              "识别用的文字模型与图标参考图都内置在安装包里，断网也能跑。"
              "软件定位是「替手点」，凡是需要用户本人确认的环节（登录、验证码、支付）一律不介入。")

    h2(doc, "1.1　主要特点")
    item(doc, "固定链路：签到过程被拆成一条前后有序的状态链，每一步只点该步该点的位置，不做链路外的任何点击。")
    item(doc, "一次学习、长期复用：每一步的点击坐标在首次安装时识别一次并写入本地配置文件，之后每次只读坐标直接点，不再重复识别。")
    item(doc, "本机离线识别：文字识别（PP-OCRv4 模型，ONNX Runtime 推理）与图标识别（参考图掩码比对）都在手机本地完成。")
    item(doc, "可追溯：每一轮签到把每一步的执行方式、单轮总用时、是否成功、签到第几天写进记录，并保留卡片局部截图。")
    item(doc, "全机型自适应：坐标不写死，一律读系统真实分辨率换算，换机型时按同一算法重新学一遍。")

    h2(doc, "1.2　适用对象")
    para(doc, "每天使用手机充电类服务、希望减少重复操作的个人用户。使用前需要自行在手机上登录被操作的应用，"
              "并授予本软件无障碍等系统权限。")

    # ---------------- 2 ----------------
    h1(doc, "2　运行环境")
    h2(doc, "2.1　硬件环境")
    table(doc, ["项目", "要求"], [
        ["设备类型", "Android 智能手机"],
        ["处理器", "ARM64（arm64-v8a）"],
        ["内存", "6 GB 及以上（文字识别常驻约占 200～400 MB）"],
        ["存储", "安装包约 31 MB，运行数据（记录与局部截图）约 1～5 MB，按 5 天滚动"],
        ["屏幕", "720×1280 及以上；主流 1080×2400、1216×2688 均已适配"],
    ])
    h2(doc, "2.2　软件环境")
    table(doc, ["项目", "要求"], [
        ["操作系统", "Android 11（API 30）及以上"],
        ["必需权限", "无障碍服务（核心）、所有文件访问（记录与试用副本跨卸载保活）"],
        ["建议权限", "修改系统设置、无限制后台运行（电池白名单）、开机自启"],
        ["网络", "不需要（仅「检查更新」「日志上传」两处可选联网）"],
        ["其他", "无需 root；有 root 的设备会额外使用只读目录存放配置，属增强项"],
    ])
    h2(doc, "2.3　开发与构建环境")
    para(doc, "开发语言 Java（JDK 17），构建工具 Gradle 8.7，Android SDK 34；"
              "文字识别推理使用 ONNX Runtime Android 1.17.1，模型为 PP-OCRv4 检测/识别模型，随安装包内置。"
              "全部源程序 37 个 Java 文件、23,179 行，与公开发布的源码仓库同源。")

    # ---------------- 3 ----------------
    h1(doc, "3　安装、权限与激活")
    h2(doc, "3.1　安装")
    para(doc, "通过安装包（APK）安装。安装包使用固定签名，新版本可直接覆盖安装，"
              "不需要卸载旧版本，签到记录与试用信息不会丢。")
    h2(doc, "3.2　权限引导")
    para(doc, "首次打开（以及每次回到首页）软件会自检五项权限，只列出当前没开的项，"
              "每项配一个「开启」按钮，点了直达对应的系统页面：")
    item(doc, "无障碍服务：核心权限，全部自动点击依赖它，必须在系统设置里手动开启。")
    item(doc, "所有文件访问：让记录与试用副本写到公共目录，卸载重装后可回灌。")
    item(doc, "修改系统设置：部分机型用于把自身加入免打扰名单。")
    item(doc, "无限制后台运行：加入电池优化白名单，避免被系统冻结。")
    item(doc, "开机自启：重启后把定时任务恢复起来（部分厂商无查询接口，引导一次即视为满足）。")
    para(doc, "权限没开全时，这份清单会一直留在首页，按返回键也关不掉，直到缺项补齐；"
              "已开启的项不会再出现。无障碍开启之后，清单顶部会出现"
              "「一键强制开启剩余权限」，由无障碍服务自己去逐项点开系统开关，"
              "跑完自动回到本软件首页，仍缺的项继续列在清单里。")
    h2(doc, "3.3　试用与激活")
    para(doc, "首次安装提供 7 天试用，过期后可自助激活（按月或按年）。"
              "试用剩余天数与授权状态会镜像到公共目录，卸载重装后只要重新开启「所有文件访问」，"
              "就会按真实剩余天数回灌，不会因为重装而重置为 7 天；签到记录同理。")

    # ---------------- 4 ----------------
    h1(doc, "4　主要功能")
    h2(doc, "4.1　自动签到链路")
    para(doc, "签到按下面这条链路严格顺序执行，不增不减：")
    item(doc, "判断弹窗：识别关闭按钮并关闭，确认关掉后把该特征存入本地弹窗库。")
    item(doc, "加油/充电：按当前帧控件树里的「加油/充电」节点取最近可点击容器中心直接点。")
    item(doc, "充电：首次安装时识别「充电」两字取中心点写入配置，之后只读配置坐标点击。")
    item(doc, "判断弹窗 → 我的：用内置灰色图标参考图做形状比对（相似度 ≥70%）取中心点，点完看该位置是否由灰变橙判断是否到达。")
    item(doc, "判断弹窗 → 会员中心 → 判断弹窗 → 返回：进入会员中心后立即签到，并截取卡片局部图存入记录。")
    item(doc, "优惠券 → 截图识别有效期 → 结束：结束时直接结束被操作应用的进程，不靠返回键退出。")
    h2(doc, "4.2　本机离线识别")
    para(doc, "文字识别使用内置 PP-OCRv4 检测与识别模型，在本机推理；图标识别使用内置真机截取的参考图做掩码比对。"
              "两类识别都只在需要的步骤上使用，坐标一旦学会就不再重复识别，从而把每轮耗时压到十几秒量级。")
    h2(doc, "4.3　坐标自学习与配置文件")
    para(doc, "软件不内置任何分辨率与像素坐标。首次安装时对每一步识别一次，把「真实分辨率 + 坐标」写入本地配置文件；"
              "此后每次只读配置直接点击。换机型或改分辨率时，按同一算法重新学习一遍，与其他机型不共享像素值。")
    h2(doc, "4.4　弹窗关闭键特征库")
    para(doc, "弹窗只认关闭图标：× / ✕ / ✖ 字形、「关闭 / 跳过 / 知道了」文字、右上角纯色小连通块，"
              "以及无障碍树里的关闭节点。点击后回读页面确认已关闭，确认关掉才把特征写入本地弹窗库；"
              "以为是关闭键但没关掉的，降级重试并留下样本，避免误学。整屏活动浮层、广告层一并归入这一步，"
              "不单独开第二条点击路径。")
    h2(doc, "4.5　签到记录")
    para(doc, "每轮签到生成一条记录：签到第几天、是否成功、单轮总用时、每一步的执行方式（节点点击 / 配置坐标 / 识别取点）、"
              "以及签到卡片的局部截图（不保存整屏）。记录按 5 天滚动保留，可在「记录」页逐条查看。")
    h2(doc, "4.6　暂停与继续")
    para(doc, "运行期间屏幕上有且只有一个「暂停 / 继续」按钮，不做其他提示；"
              "状态文字一律显示在软件界面内，避免遮挡被操作应用的界面。")
    h2(doc, "4.7　版本检查与升级")
    para(doc, "启动后检查新版本，发现新版本后台静默下载，下载完成后提示安装；"
              "安装完成后核对版本号，显示「已是最新」，并清理安装包。升级过程不影响记录与试用状态。")
    h2(doc, "4.8　日志留存与上传")
    para(doc, "运行日志写在应用私有目录，按天滚动。用户可主动选择上传（HTTP 或邮件 SMTP 两种方式），"
              "默认关闭；上传内容仅为本软件自身的运行日志，不含用户隐私数据。")

    # ---------------- 5 ----------------
    h1(doc, "5　操作说明")
    h2(doc, "5.1　首次使用")
    for i, s in enumerate([
        "安装并打开软件，按首页清单逐项开启权限；无障碍开启后可直接用「一键强制开启剩余权限」。",
        "在系统设置里为本软件开启无障碍服务（若清单提示未开启）。",
        "打开被操作的应用并完成登录，停留在其首页。",
        "回到本软件首页，点击「开始签到」。首次运行会识别并学习各步坐标，耗时略长；此后每轮都会更快。",
    ], 1):
        para(doc, "第 %d 步：%s" % (i, s))
    h2(doc, "5.2　日常使用")
    para(doc, "权限与坐标都已就绪后，每天只需打开软件点一次「开始签到」（也可由定时任务自动触发）。"
              "运行过程中不要手动操作被操作的应用，需要中断时点屏幕上的「暂停」。")
    h2(doc, "5.3　查看记录")
    para(doc, "进入「记录」页可看到最近 5 天的签到结果与卡片局部截图；每条记录都标注了当天是第几天、"
              "是否成功、单轮用时。需要排查时，可在设置里导出或上传日志。")
    h2(doc, "5.4　换手机 / 重装")
    para(doc, "换机型后首次运行会按新机型的真实分辨率重新学习坐标；卸载重装后，只要重新开启「所有文件访问」，"
              "试用剩余天数与历史记录会从公共目录回灌，不会归零。")

    # ---------------- 6 ----------------
    h1(doc, "6　关键技术说明")
    h2(doc, "6.1　链路状态机")
    para(doc, "签到被实现为一个有限状态机：每个状态只负责「确认自己该在哪一页」和「点该页该点的位置」，"
              "状态之间靠本帧页面特征推进；任何一步点空都不补点、不乱点，等本页停留超时后统一重跑，"
              "从机制上避免「乱点」。")
    h2(doc, "6.2　同帧合并")
    para(doc, "同一帧截图里若已认出当前是哪一页，就把「切换状态」与「这一步的点击」放在同一帧内完成，"
              "不再为切状态单独多截一帧、多跑一次识别，从而缩短整轮耗时。")
    h2(doc, "6.3　坐标按真实分辨率换算")
    para(doc, "所有尺寸均读系统真实分辨率（getRealSize），代码中不出现固定像素与固定分辨率；"
              "配置里保存的是「真实分辨率 + 坐标」这一对数据，跨机型按比例换算或重新学习。")
    h2(doc, "6.4　跨卸载持久化")
    para(doc, "记录、试用副本、配置在每次落盘时镜像到公共目录（含截图子目录）。"
              "应用被卸载后这些文件仍在，重装并授予「所有文件访问」即回灌，因此试用天数按真实剩余天数显示。"
              "应用私有目录内另有一份，作为无外部存储权限时的兜底。")
    h2(doc, "6.5　超时与兜底")
    para(doc, "单页停留超过 15 秒或出现纯白页，判定为卡住：结束被操作应用的进程，重新走整条链路。"
              "判定「跑偏」之前，必须先把本帧文字按链路各页认一遍，确认确实不在链路上才重跑，避免误杀。")

    # ---------------- 7 ----------------
    h1(doc, "7　异常处理与常见问题")
    table(doc, ["现象", "原因与处理"], [
        ["点「开始签到」没反应", "无障碍服务未开启。回首页看权限清单，按提示开启无障碍。"],
        ["中途停在某个页面不动", "该页停留超时（15 秒）会自动结束进程重跑；连续失败时查看记录里的执行方式与日志。"],
        ["某一步总点空", "多为页面布局变化导致坐标失效。可在设置里清除坐标配置，让软件按新布局重新学习一次。"],
        ["重装后试用又变 7 天", "「所有文件访问」没开，公共目录副本读不到。开启后回到首页会自动重算并回灌。"],
        ["一键开启权限后没回到首页", "部分系统会静默丢弃后台跳转。软件会自动用返回键兜底重试，多次仍失败可手动返回。"],
        ["签到记录没有截图", "截图权限或存储权限被回收；重新开启「所有文件访问」后再跑一轮。"],
        ["提示有验证码/滑块", "本软件不做破解，遇到即停止，请手动完成后再继续。"],
    ])

    # ---------------- 8 ----------------
    h1(doc, "8　数据与隐私")
    item(doc, "所有识别与点击都在本机完成，不上传截图、不采集通讯录、不读取短信。")
    item(doc, "软件不抓取被操作应用的网络请求，不保存账号密码，登录状态完全由被操作应用自己维护。")
    item(doc, "日志仅记录本软件自身的运行步骤与耗时，上传需用户主动触发，默认关闭。")
    item(doc, "卸载后公共目录内的记录与试用副本仍会保留，用户可自行在文件管理器中删除该目录。")

    # ---------------- 9 ----------------
    h1(doc, "9　版本与维护")
    para(doc, "当前版本 %s。软件按「小步快跑」维护：每次改动先在源码仓库对照链路基准文档核对，"
              "再在真机上跑通两轮签到后才发版；发版同时更新版本清单，保证旧版本能检测到升级。" % VER)
    para(doc, "源码、构建方式、许可与第三方组件声明见随附的开源说明文档。")

    doc.save(OUT)
    print("→ " + OUT)


if __name__ == "__main__":
    build()
