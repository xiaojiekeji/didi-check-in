#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""第二遍：清掉 r8/jadx 的 nest-mate 桥接方法（mNN$$Nest$fgetXxx / fput / m 以及剩下的 $r8$lambda$）。

做法还是一样——只搬不改：把桥接方法整段删掉，调用点还原成 Java 里本来就该写的
「对象.字段」「对象.方法(参数)」，因为内部类本来就能直接访问外部类的 private 成员。
"""
import re
import sys

PATH = sys.argv[1]
src = open(PATH, encoding="utf-8").read()
lines = src.split("\n")

DEF = re.compile(r"^\s*(?:static|public|private|final|/\*.*?\*/|\s)*[\w<>\[\].$ ]*\b(m\d+\$\$Nest\$\w+|\$r8\$lambda\$\w+)\s*\(\s*CheckinAccessibilityService checkinAccessibilityService\s*(?:,.*)?\)\s*\{\s*$")

bridges = {}   # name -> (kind, target)
out = []
i, n, removed = 0, len(lines), 0
while i < n:
    ln = lines[i]
    m = DEF.match(ln)
    if m and i + 1 < n:
        name = m.group(1)
        body = lines[i + 1].strip()
        # 允许 body 占两行（参数被拆行的情况极少，这里只处理单行）
        get = re.match(r"return checkinAccessibilityService\.(\w+);$", body)
        put = re.match(r"checkinAccessibilityService\.(\w+) = (.+);$", body)
        call = re.match(r"(?:return )?checkinAccessibilityService\.(\w+)\((.*)\);$", body)
        close_ok = lines[i + 2].strip() == "}" if i + 2 < n else False
        if close_ok and (get or put or call):
            if get:
                bridges[name] = ("get", get.group(1))
            elif put:
                bridges[name] = ("put", put.group(1))
            else:
                bridges[name] = ("call", call.group(1))
            i += 3
            removed += 1
            continue
    out.append(ln)
    i += 1
print("删除 nest/r8 桥接：%d 个" % removed)
src = "\n".join(out)


def split_args(text):
    args, depth, cur, in_str, esc = [], 0, "", None, False
    for ch in text:
        if in_str:
            cur += ch
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == in_str:
                in_str = None
            continue
        if ch in "\"'":
            in_str = ch
            cur += ch
            continue
        if ch in "([{":
            depth += 1
        elif ch in ")]}":
            depth -= 1
        if ch == "," and depth == 0:
            args.append(cur.strip())
            cur = ""
            continue
        cur += ch
    if cur.strip():
        args.append(cur.strip())
    return args


changed = 0
for name, (kind, target) in bridges.items():
    needle = "CheckinAccessibilityService." + name
    while True:
        idx = src.find(needle)
        if idx < 0:
            break
        p = idx + len(needle)
        if p >= len(src) or src[p] != "(":
            break
        depth, j = 0, p
        while j < len(src):
            if src[j] == "(":
                depth += 1
            elif src[j] == ")":
                depth -= 1
                if depth == 0:
                    break
            j += 1
        args = split_args(src[p + 1:j])
        recv = args[0] if args else "this"
        if kind == "get":
            repl = "(%s).%s" % (recv, target)
        elif kind == "put":
            repl = "((%s).%s = %s)" % (recv, target, ", ".join(args[1:]))
        else:
            repl = "(%s).%s(%s)" % (recv, target, ", ".join(args[1:]))
        src = src[:idx] + repl + src[j + 1:]
        changed += 1
print("改写调用点：%d 处" % changed)

src = src.replace("/* bridge */ ", "")
src = re.sub(r"[ \t]*/\* JADX INFO:[^*]*\*/\n", "", src)
# 2.1.384 那段里被 jadx 起了怪名字的临时变量，还原成正常变量名
src = src.replace("m60$$Nest$mexecRootQuiet", "rotNow")
src = re.sub(r"\n{3,}", "\n\n", src)
open(PATH, "w", encoding="utf-8").write(src)
print("剩余痕迹：%d" % len(re.findall(r"\$r8\$|Nest\$|ExternalSynthetic|JADX|lambda\$", src)))
