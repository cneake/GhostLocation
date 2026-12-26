#!/bin/bash
# 僵尸态复现监控 v2
# 相较 v1 的改进：降低采样频率（60s，减少轮询对被测对象的干扰）、延长窗口（60min）、
# 额外记录 lastStartId（被 startService 次数，是判断「僵尸态是否被唤醒」的关键指标）
OUT="D:/GhostLocation/diag_zombie_monitor.log"
: > "$OUT"
echo "=== 监控开始 $(date '+%F %T') ===" >> "$OUT"
echo "说明：期间请勿操作/拔线；脚本只读采样。检测到 et 停滞即自动抓现场。" >> "$OUT"

adb logcat -c 2>/dev/null
adb logcat -v time > "D:/GhostLocation/diag_zombie_logcat.txt" 2>/dev/null &
LOGCAT_PID=$!

PREV_ET=""
ALERTED=0

for i in $(seq 1 60); do
  TS=$(date '+%H:%M:%S')
  PID=$(adb shell pidof com.ghostlocation | tr -d '\r')
  LINE=$(adb shell dumpsys location | grep -m1 "last location=")
  ET=$(echo "$LINE" | grep -oE 'et=[^ ]+' | head -1)
  MOCK=$(echo "$LINE" | grep -c 'mock')
  SV=$(adb shell dumpsys activity services com.ghostlocation 2>/dev/null)
  STARTID=$(echo "$SV" | grep -oE 'lastStartId=[0-9]+')
  CRT=$(echo "$SV" | grep -oE 'createTime=-[0-9a-z]+' | head -1)
  echo "$TS pid=$PID et=$ET mock=$MOCK $STARTID $CRT" >> "$OUT"

  if [ -n "$PREV_ET" ] && [ "$ET" = "$PREV_ET" ] && [ "$ALERTED" = "0" ]; then
    echo "" >> "$OUT"
    echo "########## [$TS] 检测到僵尸态（et 停滞）##########" >> "$OUT"
    echo "--- 服务完整状态 ---" >> "$OUT"
    echo "$SV" | head -22 >> "$OUT"
    echo "--- 配置 ---" >> "$OUT"
    adb shell run-as com.ghostlocation cat /data/data/com.ghostlocation/shared_prefs/location_config.xml >> "$OUT" 2>&1
    echo "--- 推送线程 ---" >> "$OUT"
    adb shell "for t in \$(ls /proc/$PID/task 2>/dev/null); do n=\$(cat /proc/$PID/task/\$t/comm 2>/dev/null); s=\$(awk '{print \$3}' /proc/$PID/task/\$t/stat 2>/dev/null); case \"\$n\" in *Loc*) echo \"\$n state=\$s\";; esac; done" >> "$OUT" 2>&1
    echo "--- logcat 尾部 ---" >> "$OUT"
    tail -80 "D:/GhostLocation/diag_zombie_logcat.txt" >> "$OUT"
    ALERTED=1
  fi
  PREV_ET="$ET"
  sleep 60
done

kill $LOGCAT_PID 2>/dev/null
echo "=== 监控结束 $(date '+%F %T') ===" >> "$OUT"
