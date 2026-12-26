#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
v1.0.4 命中核心「防破坏」自检脚本 v2
------------------------------------
用途：每次改完代码、构建装机前跑一次，确认 v1.0.4 命中机制没有被误改。

用法：
    python D:\\GhostLocation\\tools\\check_core_unchanged.py

退出码：0 = 核心完好；1 = 核心被破坏（禁止装机）

v2 相对 v1 的改进：
    v1 只做「整文件 md5」比对 —— 一旦因为修 bug 动了哪怕一个注解就会报警，
    导致自检形同虚设（大家会习惯性忽略报警）。
    v2 改为 **区块级哈希**：把决定「坐标算出来是什么」的关键函数体单独取出来做校验，
    控制流（如 isRunning 开关、自愈逻辑）允许修改。这样：
      - 动 isRunning / 加自愈 / 加日志        → 通过（允许）
      - 动 applyDrift / accuracy / PUSH 频率  → 报警（禁止）

检查分三层：
  A. 常量/符号存在性（6 项）
  B. 数据链区块级哈希（与基线逐段比对，任一处变动即 FAIL）
  C. 整文件差异提示（仅提示，不拦截；用于人工确认改了什么）
"""
import os
import sys
import hashlib

SERVICE = r'D:\GhostLocation\app\src\main\java\com\ghostlocation\MockLocationService.kt'
BASELINE = r'E:\GhostLocation\backups\2026-09-08_2354_睡前备份\baseline_core\MockLocationService.kt.baseline'

# A 层：符号存在性
CHECKS = [
    ('PUSH_INTERVAL_MS = 50L',   'PUSH_INTERVAL_MS 必须是 50L（20Hz）'),
    ('REPIN_INTERVAL_MS = 30L',  'REPIN_INTERVAL_MS 必须是 30L'),
    ('REPIN_WINDOW_MS = 10000L', 'REPIN_WINDOW_MS 必须是 10000L'),
    ('fun applyDrift(',          'applyDrift 抖动方法必须存在'),
    ('location.accuracy = 1.0f', 'accuracy 必须硬编码 1.0f，禁止接设置项'),
    ('ACTION_REPIN',             'ACTION_REPIN 重钉广播必须存在'),
]

# B 层：区块级哈希 —— 这些区块直接决定「第三方最终拿到什么坐标」
# 整块哈希：函数体任何字符都不能动（坐标/精度/注册的真正核心）
#
# ⚠️ 踩坑记录（2026-09-10 code 12）：「PUSH 频率常量块」的截取范围是
# 从 `const val PUSH_INTERVAL_MS` 一直到 companion object 的结束花括号 `\n    }\n`。
# 因此 **companion object 里连一行注释都不能加**，加了就会误报 FAIL。
# 新增常量/静态方法请放到独立的顶层 object（如 MockWatchdog），不要塞进 companion。
BLOCKS = [
    ('applyDrift 抖动算法',        'private fun applyDrift('),
    ('createMockLocation 坐标构造', 'private fun createMockLocation('),
    ('setupMockProviders 注册',     'private fun setupMockProviders('),
    ('PUSH 频率常量块',             'const val PUSH_INTERVAL_MS'),
]

# 关键行校验：编排函数（pushMockLocation / startMockLocationLoop）修 bug 时
# 需要叠加控制流（如推送存活时间戳 lastPushMs、自愈清理），整块字节比对会误报。
# 只要下面这些「决定坐标/频率」的关键行仍在且不变，即视为数据链完好。
CRITICAL_BLOCKS = {
    'pushMockLocation 注入逻辑': [
        'val (lat, lng) = applyDrift(baseLat, baseLng)',
        'val location = createMockLocation(lat, lng, provider)',
        'locationManager.setTestProviderLocation(provider, location)',
    ],
    'startMockLocationLoop 循环': [
        'if (!isRunning) return',
        'pushMockLocation()',
        'elapsed < PUSH_BURST_DURATION_MS -> PUSH_BURST_INTERVAL_MS',
        'System.currentTimeMillis() < repinUntil -> REPIN_INTERVAL_MS',
        'else -> PUSH_INTERVAL_MS',
        'workerHandler.postDelayed(this, interval)',
    ],
}


def md5(s):
    return hashlib.md5(s.encode('utf-8')).hexdigest()


def block_after(src, marker, end='\n    }\n'):
    """从 marker 起截取到下一个顶层函数结束符（缩进 4 空格的右花括号）。"""
    i = src.find(marker)
    if i < 0:
        return None
    j = src.find(end, i)
    if j < 0:
        return None
    return src[i:j + len(end)]


def main():
    if not os.path.exists(SERVICE):
        print('[FAIL] 找不到 MockLocationService.kt：%s' % SERVICE)
        return 1
    src = open(SERVICE, encoding='utf-8', errors='ignore').read()
    base = open(BASELINE, encoding='utf-8', errors='ignore').read() \
        if os.path.exists(BASELINE) else None

    ok = True

    print('=== A. 命中常量/符号存在性 ===')
    for token, desc in CHECKS:
        hit = token in src
        print('[%s] %-28s %s' % ('OK  ' if hit else 'FAIL', token, desc))
        if not hit:
            ok = False

    print('\n=== B. 数据链区块级校验（决定坐标的函数体，必须逐字节一致）===')
    if base is None:
        print('[WARN] 基线文件不存在，跳过区块比对：%s' % BASELINE)
    else:
        for name, marker in BLOCKS:
            a = block_after(src, marker)
            b = block_after(base, marker)
            if a is None:
                print('[FAIL] %-30s 在当前源码中找不到该区块！' % name)
                ok = False
            elif b is None:
                print('[WARN] %-30s 基线中无此区块，跳过' % name)
            elif md5(a) == md5(b):
                print('[OK  ] %-30s 与基线一致' % name)
            else:
                print('[FAIL] %-30s ★ 被修改，禁止装机 ★' % name)
                ok = False

        print('\n--- 编排函数关键行校验（允许叠加控制流，关键行须在）---')
        for name, lines in CRITICAL_BLOCKS.items():
            missing = [ln for ln in lines if ln not in src]
            if missing:
                print('[FAIL] %-30s 缺少关键行：%s' % (name, missing))
                ok = False
            else:
                print('[OK  ] %-30s 关键行完好（%d 行）' % (name, len(lines)))

    print('\n=== C. 整文件差异（仅提示，控制流改动属正常）===')
    if base is not None:
        if md5(src) == md5(base):
            print('[INFO] 文件与基线完全一致（本次未改动控制流）')
        else:
            dl = len(src.splitlines())
            bl = len(base.splitlines())
            print('[INFO] 文件有改动：基线 %d 行 → 当前 %d 行（差 %+d）'
                  % (bl, dl, dl - bl))
            print('[INFO] 请确认改动仅落在控制流（isRunning / 自愈 / 日志），未触及上述区块')

    print('\n结果：%s' % ('核心完好，可以装机' if ok else '★ 核心被破坏，禁止装机 ★'))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
