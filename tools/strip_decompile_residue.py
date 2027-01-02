#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 CheckinAccessibilityService.java 里的反编译残留清干净。

做的事（纯机械搬运，不改任何逻辑）：
1. 找到 jadx/r8 生成的 synthetic 桥接方法
   `public static /* synthetic */ void $r8$lambda$xxx(CheckinAccessibilityService s, ...)`
   —— 记下「桥接名 → 目标方法名」的映射，然后整段删掉。
2. 把调用点 `CheckinAccessibilityService.$r8$lambda$xxx(接收者, 参数...)`
   还原成普通方法调用 `接收者.目标方法(参数...)`（用括号配对来切参数）。
3. `private /* synthetic */ void lambda$gotoCouponPage$10(...)` 这种名字改成
   人类可读的 `handleGotoCouponPage10(...)`，去掉 /* synthetic */ 标记。
4. 删掉 `/* loaded from: classes3.dex */`、`// from class: ...$$ExternalSyntheticLambdaNN`
   这类只有反编译器才会写的注释。
"""
import re
import sys

PATH = sys.argv[1] if len(sys.argv) > 1 else \
    "app/src/main/java/com/doubao/autocheckin/CheckinAccessibilityService.java"

src = open(PATH, encoding="utf-8").read()
lines = src.split("\n")

# ---------- 1. 收集并删除桥接方法 ----------
bridges = {}          # 桥接方法名 -> (目标方法名, 参数个数)
out = []
i = 0
removed = 0
n = len(lines)
while i < n:
    ln = lines[i]
    m = re.match(r"\s*public static /\* synthetic \*/ [\w<>\[\].]+ ([\w$]+)\(CheckinAccessibilityService checkinAccessibilityService(?:,\s*(.*))?\) \{\s*$", ln)
    if m and i + 2 < n:
        name = m.group(1)
        call = lines[i + 1]
        cm = re.search(r"checkinAccessibilityService\.(lambda\$[\w]+(?:\$\d+)?)\((.*)\);", call)
        close = lines[i + 2].strip() in ("}", "}\t", "")
        if cm and close:
            target = cm.group(1).replace("lambda$", "")          # gotoCouponPage$10
            parts = target.split("$")
            human = "handle" + "".join(p[:1].upper() + p[1:] for p in parts if p)
            bridges[name] = human
            # 顺手吃掉紧挨着的 `/* renamed from: ... */` 注释行
            if out and out[-1].strip().startswith("/* renamed from:"):
                out.pop()
            i += 3
            removed += 1
            continue
    out.append(ln)
    i += 1
lines = out
src = "\n".join(lines)
print("删除桥接方法：%d 个" % removed)

# ---------- 2. 调用点改写成普通方法调用 ----------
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
for name, human in bridges.items():
    needle = "CheckinAccessibilityService." + name
    while True:
        idx = src.find(needle)
        if idx < 0:
            break
        p = idx + len(needle)
        if p >= len(src) or src[p] != "(":
            src = src[:idx] + "@@BROKEN@@" + src[idx + len(needle):]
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
        inner = src[p + 1:j]
        args = split_args(inner)
        recv = args[0] if args else "this"
        rest = ", ".join(args[1:])
        repl = "(%s).%s(%s)" % (recv, human, rest)
        src = src[:idx] + repl + src[j + 1:]
        changed += 1
print("改写调用点：%d 处" % changed)

# ---------- 3. lambda$xxx$N -> handleXxxN ----------
def rename_lambda(mt):
    parts = [p for p in mt.group(1).split("$") if p]
    if parts and parts[0] == "lambda":
        parts = parts[1:]
    if not parts or not re.match(r"^\d+$", parts[-1]):
        return mt.group(0)
    return "handle" + "".join(p[:1].upper() + p[1:] for p in parts if p)

src, cnt = re.subn(r"lambda\$([\w]+(?:\$\d+)?)", rename_lambda, src)
print("重命名 lambda 方法：%d 处" % cnt)
src = src.replace("/* synthetic */ ", "")

# ---------- 4. 删掉反编译器专属注释 ----------
src = re.sub(r"[ \t]*/\* loaded from: classes\d+\.dex \*/\n", "", src)
src = re.sub(r"[ \t]*// from class: [\w.$]+\n", "\n", src)
src = re.sub(r"[ \t]*// from class: [\w.$]+$", "", src, flags=re.M)
src = re.sub(r"[ \t]*/\* renamed from: [^*]*\*/\n", "", src)
src = re.sub(r"\n{3,}", "\n\n", src)

open(PATH, "w", encoding="utf-8").write(src)
left = len(re.findall(r"\$r8\$|ExternalSynthetic|\$FF:|lambda\$", src))
print("剩余反编译痕迹：%d" % left)
