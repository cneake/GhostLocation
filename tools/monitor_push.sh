#!/bin/bash
# 推送停摆监控：周期采样 dumpsys location 的 et 时间戳 + 服务前台状态 + 进程PID
# 目的：抓到「推送停止」的确切时刻与其前后的 logcat，定位根因
OUT="D:/GhostLocation/diag_push_monitor.log"
: > "$OUT"
echo "=== 监控开始 $(date '+%F %T') ===" >> "$OUT"

# 后台持续抓 logcat（含全部 tag，保留证据）
adb logcat -c 2>/dev/null
adb logcat -v time > "D:/GhostLocation/diag_logcat_live.txt" 2>/dev/null &
LOGCAT_PID=$!

PREV_ET=""
STOP_REPORTED=0

for i in $(seq 1 45); do
  TS=$(date '+%H:%M:%S')
  PID=$(adb shell pidof com.ghostlocation | tr -d '\r')
  LINE=$(adb shell dumpsys location | grep -m1 "last location=")
  ET=$(echo "$LINE" | grep -oE 'et=[^ ]+' | head -1)
  MOCK=$(echo "$LINE" | grep -c 'mock')
  FG=$(adb shell dumpsys activity services com.ghostlocation 2>/dev/null | grep -c 'isForeground=true')
  echo "$TS pid=$PID et=$ET mock=$MOCK fg=$FG" >> "$OUT"

  # 检测停摆：et 与上轮完全相同 => 没有新位置被推送
  if [ -n "$PREV_ET" ] && [ "$ET" = "$PREV_ET" ] && [ "$STOP_REPORTED" = "0" ]; then
    echo "!!! [$TS] 检测到推送停摆（et 未变化）pid=$PID fg=$FG !!!" >> "$OUT"
    echo "--- 停摆时 logcat 尾部 ---" >> "$OUT"
    tail -60 "D:/GhostLocation/diag_logcat_live.txt" >> "$OUT"
    STOP_REPORTED=1
  fi
  PREV_ET="$ET"
  sleep 20
done

kill $LOGCAT_PID 2>/dev/null
echo "=== 监控结束 $(date '+%F %T') ===" >> "$OUT"
