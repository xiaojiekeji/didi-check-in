#!/usr/bin/env bash
# 一次性安装本地 git 钩子：让 pre-commit 跑 tools/check_no_decompile_residue.sh
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
chmod +x .githooks/pre-commit tools/check_no_decompile_residue.sh
git config core.hooksPath .githooks
echo "已启用 core.hooksPath=.githooks（pre-commit 会跑源程序洁净闸）"
