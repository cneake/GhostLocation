# 设置页开关可用性核查（2026-08-22）

> 核查对象：`SettingsActivity.kt` + `res/layout/activity_settings.xml`
> 当前真入口：`MainActivity.kt:230 / :277` 跳转 `SettingsActivity`（XML 顶栏"设置"按钮 + 抽屉"设置"项）。
> `FakeSettingsActivity` 仅为旧版 UI 克隆，**仅被 `.bak` 旧文件引用，当前未使用**，可忽略。

## 结论总览

| 开关 | 存储 Key | 是否真生效 | 证据 |
|------|----------|-----------|------|
| 耗电行为控制（后台常驻保活） | `power_behavior` | ✅ 真生效 | `MockLocationService.acquireWakeLock()` 读取，省电模式跳过 WakeLock；`MainActivity` 也读取用于提示 |
| 基站模拟开关 | `basestation_switch` | ✅ 真生效 | 监听直接调 `CellTowerMockProvider.enableMock`；服务启动 `onStartCommand` 读取并 `enableCellTowerMock()` |
| WiFi模拟开关 | `wifi_switch` | ✅ 真生效 | 监听直接调 `WifiMockProvider.enableMock`；服务启动读取并 `enableWifiMock()` |
| 功能增强/ROOT权限 | `root_feature` | ❌ 摆设 | 全工程仅 `SettingsActivity` 写入 + 显示 YES/NO 文字，**无任何功能读取此 flag 做权限门控** |
| 模拟APP启动后隐藏 | `hide_on_start` | ❌ 摆设 | 仅写入 `ghost_settings`，无任何读取方，不会隐藏应用 |
| 模拟APP重启(ROOT) | `restart_app_root` | ❌ 摆设 | 仅写入；无重启逻辑，开启后也不执行任何操作 |
| 记忆上次位置 | `remember_last` | ❌ 摆设 | 仅写入，无读取方，不会恢复上次位置 |

## 关键发现

1. **4 个开关是"假开关"**：`root_feature`、`hide_on_start`、`restart_app_root`、`remember_last`
   在全工程中只有「写入」（`SettingsActivity` 的 `setOnCheckedChangeListener` → `saveSetting`），
   **没有任何「读取/消费」代码**（已用 `Grep` 全局确认 `app/src/main` 下无第二处引用）。
   点开关会存值、会弹 Toast，但**不改变任何运行时行为**。

2. **`root_feature` 最具误导性**：布局文案（activity_settings.xml 第 437 行）明确声称
   "勾选增强/ROOT权限后可开启：基站模拟 / WiFi模拟 / 目标APP重启 / 摇杆模拟增强 / 系统级GPS"。
   但实际上：
   - 基站/WiFi 开关直接调用 `enableMock`，**不检查 `root_feature`**；
   - 没有任何功能读取 `root_feature` 作为权限门槛；
   - 勾选它唯一发生的副作用是 `tvRootStatus` 文字从 "NO/ROOT" 变 "YES/ROOT" + 一条 Toast。
   即该开关纯属"状态装饰"。

3. **3 个开关确实生效**：`power_behavior`、`basestation_switch`、`wifi_switch`
   均在 `MockLocationService` 被真正读取并驱动行为（WakeLock / 基站&WiFi 模拟注入）。

## 建议（待用户确认是否执行）

- **方案 A（最小改动，消除误导）**：把 4 个无效开关从设置页移除，或改为"占位/即将推出"项，
  避免用户以为开启后有效。
- **方案 B（补全功能）**：
  - `hide_on_start`：在 `MainActivity` 启动后根据此 flag 调用 `PackageManager.setComponentEnabledSetting` 隐藏启动器图标；
  - `restart_app_root`：用 root 命令 `am force-stop` + 重启目标包（需真实 root 执行通道）；
  - `remember_last`：在 `MockLocationService`/`MainActivity` 启动时读取并自动恢复上次模拟点；
  - `root_feature`：作为真实门槛——勾选后才允许基站/WiFi/摇杆增强相关操作，并在相关功能入口做 `getBoolean("root_feature")` 校验。
- 注意：即便补全，`root_feature` 的"ROOT"能力还需要底层 root 执行通道（当前 `NativeInjector` 等）真正就绪才有效。
