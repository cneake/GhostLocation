#!/bin/bash
# ============================================================
#  位置精灵 ADB 一键设置脚本（macOS / Linux）
#  作用：连上手机后跑一条命令，自动完成下列设置，几乎零点击
#    1) 开启开发者选项 + 把本应用设为模拟位置应用
#    2) 加入电池优化白名单（防后台被杀）
#    3) 授权位置权限
#    4) 启动应用
#  前置：手机「开发者选项 -> USB 调试」已打开，且电脑已装 adb 并连上设备
#  用法：chmod +x setup_adb.sh && ./setup_adb.sh
# ============================================================
PKG=com.ghostlocation

echo "============================================"
echo "  位置精灵 ADB 一键设置"
echo "  包名：$PKG"
echo "============================================"
echo
echo "[1/4] 开启开发者选项 + 设为模拟位置应用 ..."
adb shell settings put global development_settings_enabled 1
adb shell appops set "$PKG" android:mock_location allow
adb shell settings put secure mock_location "$PKG"
echo "OK"
echo
echo "[2/4] 加入电池优化白名单（防止后台被杀）..."
adb shell dumpsys deviceidle whitelist +"$PKG"
echo "OK"
echo
echo "[3/4] 授权位置权限 ..."
adb shell pm grant "$PKG" android.permission.ACCESS_FINE_LOCATION
adb shell pm grant "$PKG" android.permission.ACCESS_COARSE_LOCATION
echo "OK"
echo
echo "[4/4] 启动应用 ..."
adb shell am start -n "$PKG"/.MainActivity
echo
echo "============================================"
echo "  全部完成！"
echo "  若 App 内仍提示「未选择模拟位置应用」，请手动到"
echo "  开发者选项 -> 模拟位置应用 里确认已选「位置精灵」。"
echo "============================================"
