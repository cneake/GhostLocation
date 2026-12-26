@echo off
REM ============================================================
REM  位置精灵 ADB 一键设置脚本（Windows）
REM  作用：连上手机后跑一次，自动完成下列设置，之后摇杆可「零跳页」启动
REM    1) 开启开发者选项 + 把本应用设为模拟位置应用
REM    2) 加入电池优化白名单（防后台被杀）
REM    3) 授予悬浮窗权限（显示在其他应用上层）——避免启动摇杆跳设置页
REM    4) 授权位置权限
REM    5) 启动应用
REM  前置：手机「开发者选项 -> USB 调试」已打开，且电脑已装 adb 并连上设备
REM  用法：把手机连好，双击本文件即可
REM  说明：本脚本对「跑过它的设备」生效。普通用户直接装 APK 未跑此脚本，
REM        首次点摇杆仍会跳设置页（Android 不允许 App 在应用内代开悬浮窗权限）。
REM ============================================================
set PKG=com.ghostlocation

echo ============================================
echo   位置精灵 ADB 一键设置
echo   包名：%PKG%
echo ============================================
echo.

echo [0/5] 检查设备连接 ...
adb get-state >nul 2>&1
if errorlevel 1 (
    echo [错误] 未检测到已连接的设备。
    echo   请确认：1) 手机已开启「开发者选项 -> USB 调试」
    echo             2) 用数据线连上电脑且手机弹窗已「允许 USB 调试」
    echo   可在电脑命令行执行 "adb devices" 查看设备列表。
    goto :end
)
echo 设备已连接：
adb devices -l
echo.

echo [1/5] 开启开发者选项 + 设为模拟位置应用 ...
adb shell settings put global development_settings_enabled 1
adb shell appops set %PKG% android:mock_location allow
adb shell settings put secure mock_location %PKG%
echo OK
echo.

echo [2/5] 加入电池优化白名单（防止后台被杀）...
adb shell dumpsys deviceidle whitelist +%PKG%
echo OK
echo.

echo [3/5] 授予悬浮窗权限（显示在其他应用上层）...
adb shell appops set %PKG% SYSTEM_ALERT_WINDOW allow
echo 已发送授权命令，正在验证是否生效 ...
adb shell appops get %PKG% SYSTEM_ALERT_WINDOW 2>nul | findstr /I "allow" >nul
if errorlevel 1 (
    echo [警告] appops 授权在部分国产 ROM（如 ColorOS / MIUI / EMUI）上
    echo         可能被系统「悬浮窗管理」拦截，canDrawOverlays 仍会返回 false。
    echo   若 App 内点「同意并启用」仍跳设置页，请到系统设置手动开启：
    echo     设置 -^> 应用 -^> 应用管理 -^> 位置精灵 -^> 权限管理 -^> 悬浮窗 -^> 允许
    echo   或在「手机管家 -^> 权限隐私 -^> 悬浮窗」中找到位置精灵并允许。
) else (
    echo [成功] 悬浮窗权限已授予，摇杆可「零跳页」直接启动。
)
echo.

echo [4/5] 授权位置权限 ...
adb shell pm grant %PKG% android.permission.ACCESS_FINE_LOCATION
adb shell pm grant %PKG% android.permission.ACCESS_COARSE_LOCATION
echo OK
echo.

echo [5/5] 启动应用 ...
adb shell am start -n %PKG%/.MainActivity
echo.

echo ============================================
echo  全部完成！
echo  若 App 内仍提示「未选择模拟位置应用」，请手动到
echo  开发者选项 -^> 模拟位置应用 里确认已选「位置精灵」。
echo ============================================
:end
pause
