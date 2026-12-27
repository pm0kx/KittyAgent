#!/usr/bin/env bash
# P1：一键运行确定性回归评估基准，输出报表并与基线比对。
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew :agent:test --tests 'com.kitty.agent.eval.EvalSuiteTest' --offline "$@"
echo "=== Eval Report ==="
cat agent/build/eval/report.json | head -8
echo ""
echo "Baseline: eval/baseline.json"
