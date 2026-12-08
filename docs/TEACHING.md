# 快手TV · 实测记录与施工手册

> 状态：**已在实机跑通**（当贝 DBBOX5C / RK356x / Android 11 / 1080p@240dpi）
> 首页热点榜 → 点进话题 → 竖屏短视频硬解播放 → 上下切视频 / 左右切话题，全部验证通过。

---

## 一、这台机器上已经装好的东西

| 组件 | 位置 | 说明 |
| --- | --- | --- |
| adb | `C:\Android\platform-tools\adb.exe` | 已写入用户 PATH，新开终端直接 `adb` |
| JDK 17 | `C:\Android\jdk17\jdk-17.0.21.1+2` | `JAVA_HOME` 已写入用户环境 |
| Android SDK | `C:\Android\sdk` | platform-34 / build-tools 34.0.0 / platform-tools（离线解压，sdkmanager 因 Java 侧 SSL 受限无法联网） |
| Gradle | `C:\Android\gradle-8.7` | 已解压，PATH 已加 |
| 盒子 | `10.192.34.202:5555` | `adb devices` 应为 `device` |

构建（每次改完代码）——**必须带这三个环境变量**，否则会撞沙箱权限和 maven 超时：

```powershell
$ws = 'C:\Users\yexingyu\Documents\deepseek-harness\default-workspace'
cd "$ws\kuaishou-tv"
$env:JAVA_HOME = 'C:\Android\jdk17\jdk-17.0.21.1+2'
$env:ANDROID_HOME = 'C:\Android\sdk'
$env:ANDROID_PREFS_ROOT = "$ws\.android-home"
$env:GRADLE_USER_HOME = "$ws\.gradle"
& C:\Android\gradle-8.7\bin\gradle.bat :app:assembleDebug --no-daemon --console=plain
```

产物：`app\build\outputs\apk\debug\app-debug.apk`
包名：**`com.kstv.player.debug`**（debug 带后缀，release 是 `com.kstv.player`）

安装 / 启动 / 截图：

```powershell
adb -s 10.192.34.202:5555 install -r app\build\outputs\apk\debug\app-debug.apk
adb -s 10.192.34.202:5555 shell am start -W -n com.kstv.player.debug/com.kstv.player.MainActivity
adb -s 10.192.34.202:5555 shell screencap -p /sdcard/a.png
adb -s 10.192.34.202:5555 pull /sdcard/a.png .\shot.png
```

---

## 二、三条实测可用的数据链路（核心）

### 1. 拿身份：`did` cookie（不用登录）

```
GET https://m.kuaishou.com/     UA = 移动端
→ Set-Cookie: did=web_<32hex>; didv=<ts>
```

`www.kuaishou.com` 直连会被风控拦，**必须带这份 did**。代码：`KsClient.bootstrapCookie()`。
失效时 `invalidateCookie()` 重新换一份（`KsApi.photo()` 内已做失败重试）。

### 2. 拿内容：话题榜 GraphQL

```
POST https://www.kuaishou.com/graphql
Cookie: did=web_xxx
{"operationName":"visionHotRank","variables":{"page":"home"},"query":"query visionHotRank($page:String){visionHotRank(page:$page){result items{id name photoIds}}}"}
```

实测返回 **49 个话题 / 1300+ 个 photoId**。`result` 为 2 表示风控（`KsClient.RiskControlException`）。
代码：`KsApi.hotRank()`。

### 3. 拿播放地址：H5 作品页 SSR（不用签名）

```
GET https://v.m.chenzhongtech.com/fw/photo/<photoId>   UA = 移动端
→ HTML 里 window.INIT_STATE = {...}
```

**坑点（已解决）**：`INIT_STATE` 的**顶层 key 被字符位移编码**，不可读；但**值内部的 JSON 是明文**。所以不能用固定路径，必须递归深搜节点。

`KsParser` 的做法：
- `matchBrace()` 做字符串感知的括号匹配，把 `INIT_STATE` 整段抠出来；
- `deepFindPhoto()` 递归找同时含 `mainMvUrls` 或（`manifest` + `coverUrls`）的节点；
- `mainMvUrls[0].url` = **无水印原片直链**；
- `manifest.adaptationSet[].representation[]` = 多码率（avc/hevc，720p/1080p），按 `avgBitrate` 降序。

播放层：Media3 ExoPlayer，RK356x 走 `OMX.rk.video_decoder.avc` 硬解。
（logcat 里那堆 `OMXNodeInstance: UnsupportedIndex` 是瑞芯微解码器的常规噪音，不影响播放。）

---

## 三、工程结构

```
app/src/main/java/com/kstv/player/
├── App.kt                    Application，全局 OkHttp 初始化
├── MainActivity.kt           4 列话题卡片墙（RecyclerView + 自绘焦点态）
├── PlayerActivity.kt         竖屏播放器：上下切视频 / 左右切话题 / 确认暂停
├── SearchActivity.kt         搜索（输入 photoId 或粘贴分享链接）
├── data/
│   ├── KsClient.kt           cookie 引导、graphql、H5 GET、重定向解析
│   ├── KsApi.kt              话题榜、作品解析（LruCache 8 分钟 TTL + 后台预取）
│   ├── KsParser.kt           INIT_STATE 抠取 + 递归找 photo + 码率档位
│   └── Models.kt             Topic / Photo / VideoQuality
└── ui/Views.kt               代码生成卡片、焦点态 drawable、dp 换算
```

**为什么没有用 Leanback**：`BrowseSupportFragment` 在 `HEADERS_DISABLED` 下首行不渲染的坑很难缠，实机上出现过"标题在、卡片全空"。改成 RecyclerView + 手写焦点态（`bg_card_selector.xml`）之后一次就好。

---

## 四、遥控器键位

| 键 | 首页 | 播放页 |
| --- | --- | --- |
| 上下 | 换行 | 下一个 / 上一个视频 |
| 左右 | 换列 | 切上一个 / 下一个话题 |
| 确认 | 进入话题 | 暂停 / 继续 |
| 返回 | 退出 | 回首页 |
| 菜单 | — | 打开搜索 |

adb 模拟（调试用）：

```powershell
adb shell input keyevent 19/20/21/22/23/4/82    # 上/下/左/右/确认/返回/菜单
```

---

## 五、排错对照表

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| 首页一直"加载中" | did 没拿到 / graphql 被风控 | `adb logcat | findstr KsClient`，看 `bootstrap did=` 是否有值 |
| 首页显示"加载失败：IllegalStateException" | `visionHotRank result != 1` | 换网络（家宽比公司网宽松），或重启 App 重新 bootstrap |
| 点进去黑屏几秒后跳下一个 | 该 photo 直链过期 / 403 | 直链带时间戳签名，缓存 8 分钟；过期会自动重取，连续失败说明 cookie 死了 |
| 有声音没画面 | 盒子不吃该 HEVC 档位 | `KsParser` 已优先选 `avc`；仍黑就把 `qualities` 首选改成 `height<=720` |
| 装不上 `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | 签名/包名不一致 | `adb uninstall com.kstv.player.debug` 再装；注意 debug 有 `.debug` 后缀 |
| 编译报 `Unresolved reference: gson/R/leanback` | Kotlin daemon 起不来，增量缓存脏 | 删 `app\build` 后全量重编（本次已踩过） |
| `maven.google.com` 连接超时 | 该域名在本机网络不可达 | `settings.gradle.kts` 已固定走阿里云镜像 |
| `Could not initialize native services` | `GRADLE_USER_HOME` 指向不可写目录 | 按第一节设 `GRADLE_USER_HOME` 到工作区 |
| `validateSigningDebug: AccessDenied` | `~/.android` 不可写 | 设 `ANDROID_PREFS_ROOT` 到工作区 |

---

## 六、下一步能加什么（按性价比排序）

1. **短剧合集**：热点榜里同一个 `seriesId`/`dramaId` 的作品聚合成"剧"，播放页显示集数条 —— 这是从"刷视频"变成"看短剧"的关键一步。
2. **续播**：`SharedPreferences` 存 `photoId → positionMs`，进入先 seek。
3. **预取**：`KsApi.prefetch()` 已经有骨架，在 `onPositionDiscontinuity` 时预取下一个 photoId 即可做到切集零等待。
4. **搜索页接真实接口**：现在 `SearchActivity` 能吃 photoId 和分享链接；再补 `visionSearchPhoto`（要带完整 pcursor 分页）就能按剧名搜。
5. **清晰度菜单**：`Photo.qualities` 已经在，加一个 MENU 弹窗让用户选 480/720/1080。
6. **开机自启**：`BootReceiver` 在旧工程里写过，搬到 `com.kstv.player` 下即可（Android 10+ 需要盒子侧白名单）。
7. **release 包**：`build.gradle.kts` 里 release 已配 debug 签名，`assembleRelease` 出来的包可直接 `adb install`。

---

## 七、附：为什么不是"红果那套"

红果（`earthpanda/HongGuoTV`、`EDwinpzy/HongGuoTV`）走的是**字节系匿名设备 + v5 参数签名**（`AesV3` + 内置 sbox/magic/signKey + `x-ss-stub`），工程量在签名链和主机轮换。

快手不需要签名：**身份是 did cookie，内容是 graphql，片源是 H5 SSR 页面里的明文 JSON**。
所以快手TV的难点不在协议，而在：

1. `INIT_STATE` 顶层 key 被位移编码 → 必须递归搜；
2. 直链带时间戳 → 必须缓存 + 过期重取；
3. TV 焦点与竖屏适配 → 必须手写，Leanback 反而添乱。

这三点在上面都已经解决并在实机验证过。