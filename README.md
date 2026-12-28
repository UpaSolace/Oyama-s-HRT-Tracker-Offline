# Oyama's HRT Tracker Offline — 离线安卓版（非原项目）

> **本仓库只是原项目的离线安卓版，不是原项目，也不是原项目的新版本或官方版本。**
>
> **This repository is ONLY an unofficial offline Android port of the original project. It is not the original project and is not affiliated with or endorsed by its author.**

- 原项目 / Original project: <https://github.com/SmirnovaOyama/Oyama-s-HRT-Tracker>
- 镜像 / Mirror: <https://github.com/xunxunProjects/Oyama-s-HRT-Tracker>
- 上游版本：**v1.6.0**（tag `v1.6.0`，提交 `cb66923`）
- 本离线版版本：**1.6.0-offline.2**

这个仓库和原项目的关系只有两点：

1. 给原项目的 v1.6.0 网页应用加了一个**离线 Android WebView 壳**，打包成 APK。
2. 在离线构建中**移除/禁用了全部服务器功能**，让数据只留在设备本地。

原项目 README 保留在 [`README.upstream.md`](README.upstream.md)，中文版在
[`README.zh-CN.md`](README.zh-CN.md)。它们描述的是**原项目**的完整功能（包括本离线版
不提供的账号、云同步、分享等）；需要原项目请以上游仓库为准。本仓库保留了上游源码作为
对照与后续同步的基础，但**离线 APK 不会使用账号/云端代码**，离线构建中相应界面、导航
入口和 `/api` 请求均已被移除或拦截。

## 下载 APK

- [Oyama-HRT-Tracker-1.6.0-offline.2.apk](apk/Oyama-HRT-Tracker-1.6.0-offline.2.apk)
- SHA-256：`ce1b2d2b54428e68b9b95ced8cfd540e6b88af414a33e2526c401b2c313b6538`
- 校验文件：[apk/SHA256SUMS](apk/SHA256SUMS)

安装：在手机文件管理中打开 APK，首次安装时允许“安装未知应用”，安装后点开
**Oyama's HRT Tracker Offline**即可，不需要账号或网络。

| 项目 | 值 |
| --- | --- |
| 包名 | `com.smirnovayama.hrttracker.offline` |
| 版本 | `1.6.0-offline.2` |
| 最低系统 | Android 8.0（API 26） |
| 大小 | 约 4.8 MB |
| 签名 | 本地自签名密钥（APK v2/v3），不是商店版本 |

## 离线版包含什么

- 用药记录、用药方案、库存、化验、体重、模型参数和校准
- 药代动力学曲线、What-if、预测
- 设置、外观、语言、用药指南、OpSec 指南
- **本机系统通知服药提醒**：在“用药方案 → 用药提醒”开启，每个药可设时间；
  完全离线，重启后恢复，Android 13+ 首次开启需允许通知
- 9 种界面语言
- **文件导入**：设置 → 数据管理 → 导入数据 → 选择 JSON 文件
  （同时也保留完整备份文件的替换导入）
- **文件导出**：JSON、CSV、PDF、图片、ICS 日历
- Android 系统栏跟随应用浅色/深色主题

## 离线版移除了什么

- 账号注册、登录、密码、通行密钥、TOTP、会话、个人资料与头像
- 云备份、云同步、加密密钥轮换
- 服务器分享链接、F2F 队列、hrt-tool 设备配对
- 管理后台、透明度页面、社区投票与捐赠、站点公告
- Service Worker / PWA 缓存（APK 自带资源，更新通过重新安装 APK）

数据保存在 WebView 的本地存储中，**卸载应用会清空数据**。请定期用文件导出备份。
重新安装使用同一签名的新版本 APK 会保留数据。设置里的 `allowBackup=false` 关闭了
Android 的云备份。

APK 清单保留 `INTERNET` 权限，这是 WebView 加载本地虚拟 HTTPS 来源所需；原生层拦截
全部请求，只返回 APK 内的资源，`/api` 一律 404，外部链接交给系统浏览器。应用本身不
连接任何服务器。服药提醒另外使用本机 `POST_NOTIFICATIONS`、
`SCHEDULE_EXACT_ALARM` 和 `RECEIVE_BOOT_COMPLETED`（通知权限、精确闹钟、开机恢复）。

## 构建

源码和构建说明见 [`android/README.md`](android/README.md)。

```bash
./node_modules/.bin/tsc --noEmit
HRT_OFFLINE_BUILD=1 npm run build
cd android && ./build.sh
```

## 许可证与致谢

原项目采用 MIT License，版权归 **Joseph Smirnova Oyama** 所有（见 [`LICENSE`](LICENSE)）。
本仓库的离线 Android 封装改动同样以 MIT License 提供。

原项目的药代动力学模型与代码来自 **@LaoZhong-Mihari** 及上游贡献者；本仓库只是原项目
的离线安卓打包版，项目荣誉与版权归上游作者和贡献者。请以
[上游仓库](https://github.com/SmirnovaOyama/Oyama-s-HRT-Tracker) 为准。

**不是医疗建议。** 本应用显示的是模型估算值，不能替代血检或医生；不要仅依据本应用
开始、停止或调整任何药物。

---

## English notice

This is an **unofficial offline Android port** of
[Oyama's HRT Tracker](https://github.com/SmirnovaOyama/Oyama-s-HRT-Tracker) **v1.6.0**.
It is **not** the original project and is **not affiliated with or endorsed by** the
original author. All server-side features — accounts, sign-in, cloud sync, server-hosted
share links, passkeys/TOTP, HRT pairing, F2F, admin, community vote/donations,
transparency and site notices — have been removed from the offline build. Records stay
on the device. **File import/export remains available** (Settings → Data management),
and **dose reminders use local Android notifications** (Plan → Dose reminders). The full
source is kept for provenance and future upstream sync. Build instructions are
in [`android/README.md`](android/README.md). The original README is preserved as
[`README.upstream.md`](README.upstream.md). MIT License; original copyright Joseph
Smirnova Oyama. **Not medical advice.**
