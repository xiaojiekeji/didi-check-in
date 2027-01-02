#!/usr/bin/env bash
# 源程序洁净闸：把「反编译工具产物 / 他人代码」挡在提交与 CI 之外。
# 用法：bash tools/check_no_decompile_residue.sh   命中即 exit 1
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC="$ROOT/app/src"

fail=0
say() { printf '%s\n' "$*"; }

# 1) 反编译工具的硬标记：出现即失败
PATTERN='ExternalSynthetic|\$r8\$|r8\$lambda|\$\$Nest\$|Nest\$fget|Nest\$fput|Nest\$m|loaded from: classes|// from class:|JADX INFO|JADX WARN|jadx|apktool|compiled from:|D8\$\$SyntheticClass|/\* synthetic \*/|/\* bridge \*/'
hits="$(grep -rnE "$PATTERN" "$SRC" --include='*.java' 2>/dev/null || true)"
if [ -n "$hits" ]; then
  say "✗ 发现反编译工具产物："
  say "$hits"
  fail=1
fi

# 2) 反编译器生成的类文件命名：出现即失败
bad_files="$(find "$SRC" -name '*ExternalSyntheticLambda*' -o -name '*$$Nest*' 2>/dev/null || true)"
if [ -n "$bad_files" ]; then
  say "✗ 发现反编译器生成的合成类文件："
  say "$bad_files"
  fail=1
fi

# 3) 机器命名的 lambda 方法名：只告警（避免与日志字符串里的堆栈冲突）
lam="$(grep -rnE 'void lambda\$[A-Za-z0-9_]+\$[0-9]+\(' "$SRC" --include='*.java' 2>/dev/null || true)"
if [ -n "$lam" ]; then
  say "! 提示：出现 lambda$outer$N 机器名（javac 产物命名），建议改成语义名："
  say "$lam"
fi

# 4) 他人代码痕迹：出现即失败（本项目版权头是 Copyright (c) 2026 xiaojiekeji，其余一律不许）
oth="$(grep -rniE 'copyright|spdx-filecopyrighttext|licensed under' "$SRC" --include='*.java' 2>/dev/null \
        | grep -vi 'xiaojiekeji' || true)"
if [ -n "$oth" ]; then
  say "✗ 发现非本项目版权头："
  say "$oth"
  fail=1
fi

# 5) 规模体检（写进输出，便于软著申报对齐行数）
n="$(find "$SRC" -name '*.java' | wc -l | tr -d ' ')"
l="$(find "$SRC" -name '*.java' -print0 | xargs -0 cat 2>/dev/null | wc -l | tr -d ' ')"

if [ "$fail" -ne 0 ]; then
  say "✗ 源程序洁净检查未通过（详见上面命中项）。规则见 docs/open-source.md 第 3 节。"
  exit 1
fi

say "源码 ${n} 个文件 / ${l} 行；未发现反编译残留 → OK"
exit 0
