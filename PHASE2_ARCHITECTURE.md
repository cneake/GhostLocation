# GhostLocation Phase 2 架构文档

## 目标
实现 NoRoot 进程注入 + ART Hook，复刻并超越 Fake Location 的能力。

## 架构概览

```
GhostLocation/
├── app/                          # 宿主 App (现有)
│   ├── MainActivity.kt           # UI + 目标 App 选择
│   ├── MockLocationService.kt    # 前台服务 (保留 addTestProvider 作为 fallback)
│   └── ...
│
├── injector/                     # 【新增】ptrace 注入器
│   ├── src/
│   │   ├── injector_main.c       # 主注入逻辑
│   │   ├── injector_jni.c        # JNI 接口 (Java 调用)
│   │   ├── ptrace_utils.c        # ptrace 操作封装
│   │   ├── remote_call.c         # 远程函数调用 (ARM64/ARM32)
│   │   └── so_loader.c           # SO 注入 (dlopen)
│   └── CMakeLists.txt
│
├── payload/                      # 【新增】Hook payload
│   ├── src/
│   │   ├── payload_main.cpp      # Payload 入口 (JNI_OnLoad)
│   │   ├── hook_location.cpp     # LocationManager Hook
│   │   ├── hook_tencent.cpp      # 腾讯定位 SDK Hook
│   │   ├── hook_amap.cpp         # 高德定位 SDK Hook
│   │   ├── hook_cell.cpp         # TelephonyManager/基站 Hook
│   │   ├── hook_wifi.cpp         # WifiManager Hook
│   │   └── config_reader.cpp     # 配置读取 (文件/ContentProvider)
│   ├── yahfa/                    # YAHFA ART Hook 引擎 (子模块)
│   └── CMakeLists.txt
│
└── shared/                       # 【新增】跨进程配置定义
    └── config.proto / Config.kt  # 配置数据结构
```

## 数据流

```
用户选择目标 App + 坐标
        ↓
MainActivity 写入配置 (/data/local/tmp/ghostloc_config.json)
        ↓
启动模拟 → Injector.nativeInject("com.target.app")
        ↓
ptrace attach → 远程 mmap → 写入 SO 路径
        ↓
远程调用 dlopen("/data/local/tmp/libghostloc_payload.so")
        ↓
JNI_OnLoad 执行 → YAHFA 初始化 → 注册所有 Hook
        ↓
目标 App 调用定位 API → 被 Hook 改写为虚拟坐标
        ↓
打卡 App 读取到虚拟位置 → 打卡成功
```

## 关键技术点

### 1. ptrace 注入可行性
- **YAMA**: ColorOS 14 实测 Fake Location 成功 → ptrace_scope 应为 0 或未启用
- **SELinux**: 需测试 `getenforce`，若为 Permissive 则无障碍；若为 Enforcing 需确认 `untrusted_app` 是否有 `ptrace` 权限
- **架构支持**: ARM64 (主流) + ARM32 (兼容)

### 2. YAHFA ART Hook
- 支持 Android 5.0 - 13+ (API 21-33+)
- 替换 ArtMethod 入口点，无需修改 code_cache
- 比 Xposed 更轻量，适合 payload 注入

### 3. Hook 目标优先级
| 优先级 | 目标 | 说明 |
|--------|------|------|
| P0 | LocationManager | 系统 GPS/Network/Passive，百度地图等标准 App |
| P0 | AMapLocationClient | 高德 SDK，网格通/钉钉/微信等 |
| P0 | TencentLocationManager | 腾讯 SDK，腾讯系 App |
| P1 | TelephonyManager | 基站信息，反检测关键 |
| P1 | WifiManager | WiFi 指纹，反检测关键 |
| P2 | GMS Fused | 国行通常无效 |

### 4. 反检测策略
- `Location.isFromMockProvider()` → 强制返回 false
- 基站信号强度模拟真实值 (-70 ~ -90 dBm)
- WiFi BSSID 模拟真实路由器 MAC
- 时间连续性 (避免位置瞬移)

## 构建流程

```bash
# 1. 构建 YAHFA
pushd payload/yahfa/library
ndk-build  # 或 CMake
popd

# 2. 构建 payload
pushd payload
mkdir build && cd build
cmake -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a \
      -DANDROID_PLATFORM=android-34 ..
make
popd

# 3. 构建 injector
pushd injector
mkdir build && cd build
cmake -DCMAKE_TOOLCHAIN_FILE=$NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a \
      -DANDROID_PLATFORM=android-34 ..
make
popd

# 4. 集成到 app
# 将 libghostloc_payload.so 放入 assets
# 将 injector 可执行文件放入 lib/arm64-v8a/
```

## 待办清单

- [ ] 真机验证 ptrace_scope / SELinux
- [ ] 完善 injector 远程调用 (mmap + dlopen)
- [ ] 集成 YAHFA 并完成 Hook 注册
- [ ] 实现所有 Hook 模块 (location/tencent/amap/cell/wifi)
- [ ] 配置通道 (JSON 文件 + ContentProvider)
- [ ] 反检测优化 (isFromMockProvider, 信号强度)
- [ ] 测试: 百度地图 → 高德地图 → 网格通 → 微信/钉钉

## 参考

- Fake Location 逆向配方: `ghostlocation_hook_recipe_phase1_20260809.md`
- YAHFA: https://github.com/PAGalaxyLab/YAHFA
- ptrace 注入技术: `/proc/pid/mem`, `/proc/pid/maps`, PTRACE_PEEKDATA/POKEDATA
