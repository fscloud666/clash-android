# Clash (Android)

一款轻量、干净的 Android 原生规则代理客户端，基于 Kotlin + Jetpack Compose 构建，内嵌开源 `mihomo` 核心。没有广告、没有第三方统计追踪，所有配置仅保存在本机。

## 工作原理

1. **流量接管**：应用通过 Android 系统 `VpnService` 建立本地虚拟 TUN 网卡，并按分应用代理黑白名单决定哪些应用进入隧道。
2. **协议栈与分流**：将 TUN 文件描述符交给内嵌的 `mihomo` 核心（采用用户态 `gVisor` 协议栈），结合内置的离线地理数据库（Country / ASN / GeoIP / GeoSite）与 `fake-ip` DNS 完成规则匹配与多协议出站转发。
3. **防回环机制**：核心发起的出站 socket 统一通过 `VpnService.protect(fd)` 标记直出物理网卡，避免代理流量死循环。
4. **内核热保活**：应用启动时后台预热内核与当前配置，断开连接时仅关闭 TUN 通道而不销毁已解析的规则树，实现快速开关切换。

## 主要功能

- **多协议与订阅兼容**：支持 Clash / Mihomo YAML 订阅、Base64 订阅自动转换、本地 YAML 导入编辑，以及单/多行节点链接（`vmess` / `vless` / `ss` / `trojan` / `hysteria2`）直接导入。
- **纵向策略组与全协议测速**：严格按照配置文件顺序纵向折叠展示策略组，支持并发 HTTP 204 隧道测速（完整兼容 Hysteria2 / QUIC 节点）与按延迟排序。
- **内置网络工具**：提供域名连通性与分流规则诊断（查看命中规则与实际出站节点），以及 Cloudflare 实时下载/上传带宽与延迟测速。
- **分应用代理**：支持黑名单/白名单模式、隐藏系统应用、仅看已选、实时搜索和批量操作。
- **局域网共享与系统集成**：支持查看本机网络接口、开启混合代理端口及用户名/密码鉴权；支持下拉通知栏快捷磁贴、始终开启的 VPN、开机自启与隐藏常驻通知。

## 构建说明

- **云端自动打包**：推送代码到 GitHub 后，Actions 会自动编译 `mihomo` 安卓核心、内置地理数据库并签名发布到 **Releases**。
- **本地构建**：需安装 Go 1.24+ 与 Android Studio（SDK 35 + NDK），先运行 `./scripts/build-core.sh` 生成 `app/libs/clash-core.aar`，再用 Android Studio 打开构建即可。
