# 位置精灵 (ghostlocation)

Android 虚拟定位应用，LSPosed 模块级实现，强反检测 + 隐匿运行。

## 项目结构

```
ghostlocation/
├── app/                          # 宿主 App（用户界面 + 配置）
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/ghostlocation/
│       │   └── MainActivity.kt   # 主界面逻辑
│       └── res/                  # 布局/资源
├── lsposed/                      # LSPosed 模块（核心 Hook）
│   ├── build.gradle.kts
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/xposed_init    # 模块入口声明
│       └── java/com/ghostlocation/lsposed/
│           └── HookEntry.kt      # Hook 核心代码
├── build.gradle.kts              # 根级配置
├── settings.gradle.kts
├── gradle.properties
└── gradlew / gradlew.bat         # Gradle Wrapper
```

## 技术架构

### 双模块设计
- **app（宿主）**：纯 UI，无 Root 权限，负责配置界面、地图选点、目标 App 选择
- **lsposed（模块）**：Hook 目标进程，系统级拦截定位 API，对目标 App 完全透明

### 通信机制
```
宿主 App                              LSPosed 模块
   │                                       │
   ├── 用户选择位置/目标 App                │
   ├── 写入 shared_prefs (MODE_WORLD_READABLE)
   │                                       │
   │                              读取 /data/data/com.ghostlocation/
   │                              /shared_prefs/location_config.xml
   │                                       │
   │                              Hook target app 进程
   │                              返回伪造坐标
```

### 隐匿性设计（分层）
1. **Mock 标志抹除** — isMock() / isFromMockProvider() / AppOps 返回 0
2. **开发者选项隐藏** — Settings.Secure mock_location → "0"
3. **调用栈清洗** — 抹除 Xposed/LSPosed 类名
4. **Class.forName 拦截** — 敏感类返回 ClassNotFoundException
5. **GPS 噪声注入** — Ornstein-Uhlenbeck 随机漂移 ≤ 4m

## 开发环境

- **Android Studio**：Giraffe (2023.2.1) 或更高
- **JDK**：17
- **Gradle**：8.5（Android Studio 内置）
- **Target SDK**：34 / Min SDK：26

### 导入步骤
1. Android Studio → File → Open → 选 `D:\ghostlocation`
2. 等待 Gradle Sync 完成
3. Build → Build APK

### 构建输出
- 宿主 App：`app/build/outputs/apk/debug/app-debug.apk`
- LSPosed 模块：`lsposed/build/outputs/apk/release/lsposed-release.apk`

## 安装流程

### 1. 安装宿主 APK
普通安装，无需 Root。

### 2. 安装 LSPosed 模块 APK
将 `lsposed-release.apk` 拷贝到手机安装（签名需一致）。

### 3. LSPosed Manager 激活
打开 LSPosed Manager → 模块 → 启用「位置精灵」→ 选择目标应用（如钉钉）

### 4. 配置虚拟位置
打开「位置精灵」App → 在地图上选择位置 → 添加目标应用 → 点击「应用」

## 目标 App 检测对抗

| 检测手段 | 对抗方式 |
|---------|---------|
| `Location.isMock()` | Hook 返回 false |
| `Location.isFromMockProvider()` | Hook 返回 false（Android 12+）|
| `Settings.Secure.mock_location` | Hook 返回 "0" |
| `AppOpsManager OP_MOCK_LOCATION` | 返回 MODE_IGNORED |
| StackTrace 含 xposed/libxposed | 清洗调用栈 |
| `Class.forName("de.robv.android.xposed.*")` | 返回 ClassNotFoundException |
| FFT 检测静态坐标 | OU 随机漂移 |
| GPS 精度恒定 | 布朗运动波动 |
| 瞬移检测 | 速度上限限制 |

## 待开发功能

- [ ] 地图选取 Activity（高德/Google Maps SDK）
- [ ] 目标 App 列表选择界面
- [ ] 坐标系自适应（GCJ-02 / BD-09 / WGS-84 按 App 分别设置）
- [ ] 路线导航 + 随机漂移
- [ ] Wi-Fi / 基站指纹注入
- [ ] NMEA 卫星数据生成
- [ ] LSPosedConfigService 模块配置界面

## 注意事项

- 本项目仅供学习研究使用
- 不得用于金融风控绕过、游戏作弊、虚假考勤等违规场景
- 使用前请了解当地法律法规

## 版权与授权

版权所有 © 2026 安宁亚蓝信息技术有限公司。保留所有权利。

本仓库源码允许在个人学习、研究及非商业用途下查看、修改与二次开发，须同时满足：

1. **公开修改代码**：任何基于本项目的修改或衍生版本，须将修改后的完整源码公开，保留本版权与授权声明，并向原仓库提 PR 或 Issue 告知发布地址。
2. **商用需授权**：任何商业用途（含销售、收费服务、集成进商业产品、企业商用）均须事先取得版权方书面授权。
3. **保留声明**：不得去除或改写本声明。

详见 [COPYRIGHT.md](COPYRIGHT.md)。未按上述条款使用的，视为未获授权。
