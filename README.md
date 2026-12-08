# 快手 TV（KuaishouTV）整合包

> 把散在三处的快手 TV 相关文件合并到这里：源码、各版本 APK、文档、工具、接口样本、盒子端信息。
> 整合时间 2026-12-08 09:50。原始位置见文末「来源」。

---

## 0. 先看这个：盒子桌面上那个「快手TV」是哪一份

| 项 | 值 |
| --- | --- |
| 包名 | `com.kstv.player.debug` |
| 版本 | versionName **1.3** / versionCode 4 |
| 入口 | `com.kstv.player.FeedWebActivity`（Leanback 启动项） |
| 对应 APK | **`apk\06-kuaishou-tv-remote-debug-1741-盒子当前版.apk`**（7,200,499 B，MD5 `B92AEC28…C8B08A`） |
| 权威副本 | `apk\device-installed-base.apk` —— 直接从盒子里 `/data/app/.../base.apk` 拉回来的，与 06 版哈希完全一致 |
| 源码 | `src\kuaishou-tv\`（与 06 版同一次构建） |

之前桌面上出现过**两个**「快手TV」图标，那是 release 包 `com.kstv.player`（v1.3，`apk\history\02-…release-v1.3.apk`）也在的时候；现在设备上只剩 debug 这一个，所以图标剩一个。

---

## 1. 目录结构

```
C:\kuaishoutv\
├─ README.md                  ← 本文件
├─ apk\                       只留最后一版（+ 设备实际安装包）；历史版本在 apk\history\
├─ src\
│   ├─ kuaishou-tv\           ★ 当前线上版本源码（对应 06 APK）
│   ├─ legacy-yg\             更早的一套代码快照（包名 com.yg.kstv，含 MediaProxy/BootReceiver）
│   └─ upstream-KuaishouTV-main\  上游开源参考仓库（com.dongpiandi.kuaishoutv）
├─ docs\                      ENV.md / README.md / TEACHING.md + 6 张实机截图
├─ tools\                     ks_api.py、ks.ps1、verify.ps1、deep_parse.ps1
├─ samples\                   接口原始响应样本（hotRank / INIT_STATE 等）
└─ device\                    盒子端信息（包名、磁盘路径、数据目录、命令速查）
```

---

## 2. APK 版本时间线

**`apk\` 根目录只保留最后一版**（当前**只有一个 APK 文件**），其余全部移入 `apk\history\`（目录内附 `README.md` 说明与恢复命令）。

| 位置 | 文件 | 时间 | 包名 | 说明 |
| --- | --- | --- | --- | --- |
| **根目录** | **`06-kuaishou-tv-remote-debug-1741-盒子当前版.apk`** | 12-07 17:41 | `com.kstv.player.debug` 1.3 | **最后一版；盒子上跑的就是这个**（7,200,499 B，MD5 `B92AEC28…C8B08A`） |
| `history\` | `device-installed-base-与06同内容.apk` | — | 同上 | 从设备拉回的权威副本，**与 06 同一文件内容**（MD5 完全一致），不属于另一个版本 |
| `history\` | `01-app-debug-1558-v1.0.apk` | 12-07 15:58 | `.debug` 1.0 | 最早能跑通的一版（首页 + 播放） |
| `history\` | `02-kuaishou-tv-1.4-release-v1.3.apk` | 12-07 16:30 | `com.kstv.player` 1.3 | release 签名版（文件名写 1.4，包里是 1.3） |
| `history\` | `03-kuaishou-tv-top-nav-debug-1641.apk` | 12-07 16:41 | `.debug` 1.3 | 加顶部导航 |
| `history\` | `04-kuaishou-tv-search-login-debug-1658.apk` | 12-07 16:58 | `.debug` 1.3 | 加搜索 + 扫码登录 |
| `history\` | `05-kuaishou-tv-fit-debug-1724.apk` | 12-07 17:24 | `.debug` 1.3 | 画面适配修正 |

---

## 3. 代码地图（`src\kuaishou-tv\app\src\main\java\com\kstv\player\`）

| 文件 | 大小 | 职责 |
| --- | --- | --- |
| `FeedWebActivity.kt` | 28.2 KB | 主界面：全屏 WebView 壳 + 焦点/遥控键处理 + 生命周期 |
| `InjectedJs.kt` | 15.3 KB | 注入到 `www.kuaishou.com` 页面里的 JS（改布局、接管按键、卡片渲染） |
| `PlayerActivity.kt` | 11.4 KB | 播放器（Media3） |
| `MainActivity.kt` | 5.6 KB | 启动/入口分流 |
| `SearchActivity.kt` | 4.7 KB | 搜索页 |
| `JsBridge.kt` | 1.4 KB | JS ↔ Java 桥 |
| `data\KsClient.kt` | 6.4 KB | OkHttp 封装：did cookie 引导、HTML 抓取、重定向解析、GraphQL |
| `data\KsApi.kt` | 5.1 KB | 业务接口：热点榜 / 单条作品 |
| `data\KsParser.kt` | 6.2 KB | 解析 SSR 里的 `INIT_STATE`、GraphQL 响应 |
| `data\Models.kt` | 0.9 KB | 数据模型 |
| `ui\Views.kt` | 2.9 KB | 自绘 View/焦点态 |

## 4. 数据是怎么来的（两跳，都不需要签名）

1. **热点榜**：`POST https://www.kuaishou.com/graphql`，`operationName=visionHotRank`（带 `did` cookie）
   - `did` 由 `KsClient` 先 GET `https://m.kuaishou.com/`，从 `Set-Cookie` 里取 `web_<32hex>` 形式的 cookie
2. **单条作品**：`GET https://v.m.chenzhongtech.com/fw/photo/<photoId>`（SSR 页，免签）
   - 页面里内嵌 `window.INIT_STATE`，取出 `mainMvUrls` 得到播放直链
3. 内存缓存 TTL 8 分钟（`KsApi.TTL_MS`），`prefetch()` 预取下一条

原始响应样本在 `samples\`（`graphql-visionHotRank-响应.json`、`ssr-INIT_STATE-响应.json`）。

---

## 5. 装机

```powershell
$d = '10.192.34.202:5555'
adb connect $d
adb -s $d install -r "C:\kuaishoutv\apk\06-kuaishou-tv-remote-debug-1741-盒子当前版.apk"
adb -s $d shell "am start -W -n com.kstv.player.debug/com.kstv.player.FeedWebActivity"
```

U 盘方案：把 APK 拷 U 盘 → 盒子「文件管理器」打开安装（设置里允许未知来源）。

卸载旧版 / 排错：

```powershell
adb -s $d uninstall com.kstv.player.debug     # 只删调试包，不影响 release 包
adb -s $d logcat -s KsApi KsClient FeedWebActivity
```

## 6. 重新编译

环境已装好，坑也踩过了，见 `docs\ENV.md`。**唯一正确的命令**：

```powershell
$ws = 'C:\kuaishoutv\src\kuaishou-tv'
cd $ws
$env:JAVA_HOME          = 'C:\Android\jdk17\jdk-17.0.21.1+2'
$env:ANDROID_HOME       = 'C:\Android\sdk'
$env:ANDROID_SDK_ROOT   = 'C:\Android\sdk'
$env:ANDROID_PREFS_ROOT = "$ws\.android-home"
$env:GRADLE_USER_HOME   = "$ws\.gradle"
$env:TEMP = "$ws\.tmp"; $env:TMP = "$ws\.tmp"
& C:\Android\gradle-8.7\bin\gradle.bat :app:assembleDebug --no-daemon --console=plain
```

产物：`app\build\outputs\apk\debug\app-debug.apk`
（`.android-home` / `.gradle` / `.tmp` 是我复制时排除掉的缓存目录，首次编译会自己重建。）

五个必须知道的坑（sdkmanager 连不上网、GRADLE_USER_HOME、ANDROID_PREFS_ROOT、Kotlin daemon、maven 只能走阿里云）都在 `docs\ENV.md`。

---

## 7. 三个原始位置（本目录是整合副本，原件仍在）

| 内容 | 原始路径 |
| --- | --- |
| 当前源码 + docs + tools | `C:\Users\yexingyu\Documents\Codex\2026-12-07\he\work\kuaishou-top-nav\` |
| 同款源码（内容逐文件一致）+ legacy-yg + dist | `C:\Users\yexingyu\Documents\deepseek-harness\default-workspace\kuaishou-tv\` |
| 各历史 APK | `C:\Users\yexingyu\Documents\Codex\2026-12-07\he\outputs\` |
| 上游参考仓库 | `C:\Users\yexingyu\Documents\deepseek-harness\default-workspace\repo-kuaishou\KuaishouTV-main\` |

> 两套源码的 `app\src` 逐文件 MD5 完全相同，所以 `src\kuaishou-tv` 只保留一份；
> 工作区那套独有的 `legacy-yg\`（更早的 com.yg.kstv 代码）单独放在 `src\legacy-yg\`。

---

## 8. 缺什么 / 没整合的

- `app\build\`、`.gradle\`、`.tmp\`、`.android-home\` 等构建缓存**没有**复制（可重建，省 60 MB+）。
- 设备端 WebView 数据（`/data/user/0/com.kstv.player.debug/app_webview/`，含 Cookie，22.9 MB 缓存）**没有**导出 —— 属于登录态/隐私数据，留在盒子上；真要备份见 `device\盒子信息.md` 的命令。

---

## 9. 文档索引

| 文档 | 内容 |
| --- | --- |
| [`docs\ENV.md`](docs/ENV.md) | 编译环境与五个坑 |
| [`docs\TEACHING.md`](docs/TEACHING.md) | 从零实现的教学稿 |
| [`docs\README.md`](docs/README.md) | 项目说明 |
| [`docs\05-快手TV与灯塔TV-数据链路对照.md`](docs/05-快手TV与灯塔TV-数据链路对照.md) | **快手TV（WebView 壳）与灯塔TV（原生复刻抖音接口）的严密对照**：七段链路逐段比对、结构性差异、实机日志、样本与 APK 取证 |
| [`apk\README.md`](apk/README.md) | APK 存放规则：根目录只留最后一版，历史版本在 `history\` |
| [`context\默认工作区会话1-上下文.md`](context/默认工作区会话1-上下文.md) | 从默认工作区首个会话继承的上下文（设备状态、工程位置、未完成事项） |