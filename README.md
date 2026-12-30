# ClashLite (Android)

参考 [clash.md](https://clash.md/zh/) 极简原生设计理念打造的 **Android 端精简代理客户端**，底层基于开源 **mihomo (Clash.Meta)** 内核，并内置 **Karing 风格的分应用代理**与**系统下拉快捷磁贴**。

## 核心特性

- **极简原生界面（Kotlin + Jetpack Compose + Material 3）**：无广告、无第三方统计追踪，支持深浅色主题与跟随系统。
- **mihomo 全协议支持**：通过 Go + `gomobile` 桥接 `mihomo` 内核，兼容标准 Clash / Mihomo YAML 配置（SS / VMess / VLESS / Trojan / Hysteria2 / TUIC / WireGuard 等）。
- **首页仪表盘**：一键启停、连接时长、实时上下行速率与总流量、规则 / 全局 / 直连模式切换。
- **代理节点管理**：分组查看、一键并发测速、按延迟排序、点击切换节点。
- **配置订阅管理**：支持 URL 订阅导入与一键更新（自动解析 `Subscription-Userinfo` 剩余流量和到期时间）、本地 YAML 导入、内置轻量 YAML 编辑器。
- **Karing 风格分应用代理**：
  - 读取本机已安装应用（含图标、应用名、包名）
  - **黑名单模式（绕过选中应用）** / **白名单模式（仅代理选中应用）**
  - **隐藏系统应用**开关、**仅看已选**筛选、实时搜索、已选应用自动置顶
  - 支持对当前筛选列表一键 **全选 / 反选 / 清空**
  - 自动排除自身包名，避免 VPN 回环
- **系统下拉快捷磁贴（Quick Settings Tile）**：对应 iOS 控制中心开关，下拉通知栏即可一键启停。
- **始终开启（Always-On VPN）与开机自启**：声明 `android.net.VpnService.SUPPORTS_ALWAYS_ON`，支持系统级「始终开启的 VPN」自动拉起，并提供一键跳转入口及开机自动连接开关。

## 目录结构

```text
ClashLiteAndroid/
├── core/                         # Go mihomo 内核桥接层 (gomobile)
│   ├── go.mod
│   └── bridge.go
├── scripts/
│   └── build-core.sh             # 一键编译 app/libs/clash-core.aar
├── .github/workflows/
│   └── build-apk.yml             # GitHub Actions 自动编译内核并打包 APK
└── app/                          # Android Kotlin + Compose 主工程
    └── src/main/java/com/clashlite/android/
        ├── core/MihomoBridge.kt  # 内核反射桥接（无 AAR 时也可正常编译 UI）
        ├── data/                 # 数据模型、DataStore 设置、订阅与已安装应用仓库
        ├── service/              # ClashVpnService (TUN + 分应用路由)、ClashTileService
        └── ui/                   # Dashboard / Proxies / Profiles / Settings / PerAppProxy
```

## 构建方式

### 方式一：GitHub Actions 自动云端打包（推荐，本机无需配置环境）

1. 将本目录推送到你的 GitHub 仓库。
2. 打开仓库的 **Actions → Build ClashLite APK → Run workflow**。
3. 构建完成后直接在 Artifacts 中下载 `ClashLite-debug-apk` 安装到安卓手机即可。

### 方式二：本机编译（Android Studio + Go）

1. 安装 **Android Studio**（带 Android SDK 35 与 NDK）和 **Go 1.23+**。
2. 设置 `ANDROID_HOME` 环境变量后，先编译 `mihomo` 内核 AAR：
   ```bash
   chmod +x scripts/build-core.sh
   ./scripts/build-core.sh
   ```
3. 用 Android Studio 打开项目根目录，等待 Gradle Sync 完成后点击 **Run** 或执行 `gradle assembleDebug`。

> 注：即使尚未执行 `build-core.sh`，Android Studio 也能直接编译运行并预览完整 UI 和分应用代理交互；打包 `app/libs/clash-core.aar` 后即自动启用完整 `mihomo` 代理内核。
