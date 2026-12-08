# 快手TV（KuaishouTV）

把快手搬到电视盒子上，**打开就是推荐流、能扫码登录、按你的口味推荐**。已实测跑通。

- 包名：`com.kstv.player`
- 产物：`dist/kuaishou-tv-1.1.apk`（5.4 MB，已签名，可直接 `adb install`）
- 已验证设备：DBBOX5C / rockchip rk356x / **Android 11** / 1080p / Android WebView

![推荐流](docs/screenshots/01-recommend-feed.png)

---

## 一、遥控器怎么用

| 按键 | 作用 |
| --- | --- |
| **上 / 下** | 上一个 / 下一个视频 |
| **左 / 右** | 快退 / 快进 5 秒 |
| **确认** | 暂停 / 继续 |
| **菜单键** | 打开扫码登录（已登录时显示昵称） |
| **返回** | 连按两次退出（第一次弹「再按一次返回键退出」） |

打开 App 直接就是「精彩推荐」流并自动播放，不用先选分类。

---

## 二、扫码登录

按**菜单键** → 弹出快手官方登录框（「快手APP登录 / 手机号登录」两个 Tab）→ 手机快手扫二维码即可。

![扫码登录](docs/screenshots/02-qr-login.png)

登录后：

- 推荐流由官方算法按你的观看/点赞历史生成（页面原话：**「登录后看更多喜欢的视频」**）
- 登录态存在 App 内的 WebView Cookie 里（`onPause` 时主动 `CookieManager.flush()` 落盘），重启 App 仍是登录状态
- 卸载 App 会清掉登录态，需要重新扫码

---

## 三、技术路线：为什么是 WebView（这是关键决策）

一开始我尝试直连接口，把能不用签名的都打通了：

| 步骤 | 接口 | 是否需要签名 |
| --- | --- | --- |
| 取 did | `GET https://m.kuaishou.com/` → `Set-Cookie: did=web_xxx` | 免签 |
| 话题榜 | `POST https://www.kuaishou.com/graphql` `visionHotRank` | **免签**（49 话题 / 1309 视频） |
| 单条详情 | `GET https://v.m.chenzhongtech.com/fw/photo/<photoId>` | 免签（SSR） |
| 无水印直链 | 页面 `window.INIT_STATE` → 递归找 `mainMvUrls` | 免签 |

**但个性化推荐走不通。** 推荐流是这几个：

```
/rest/v/feed/hot          ← 推荐流
/rest/v/feed/liked        ← 赞过的
/rest/v/profile/feed      ← 某人作品
/rest/v/profile/history/list ← 观看历史
```

它们属于 `/rest/v/*`，请求必须带 **`__NS_hxfalcon`（sig4 签名，形如 `HUDR_...$HE_...`）+ `kww` 请求头**。而：

- `kww` = 页面初始化时冻结的 `kwfv1` 快照，绑定浏览器指纹（`window.kwpsec`）
- `__NS_hxfalcon` 由混淆安全 SDK「falcon」生成，签名里含 `startupRandom`、递增计数器、query、body

参考 [cv-cat/KuaiShou-Spider](https://github.com/cv-cat/KuaiShou-Spider) 有完整纯 Python 复刻（`utils/sign/falcon_pure.py`、`kww_pure.py`、`sig3_pure.py`，逐字节对齐真实抓包），但那是 JS 混淆引擎的等价实现，**移植到 Kotlin 不现实**。

实测还确认：headless Chrome 请求 `www.kuaishou.com/new-reco` 直接被风控返回 `{"result":2}`，而**真实 Chrome / 真机 WebView 完全正常**——风控看的是运行环境本身。

所以最终方案：

> **让官方页面跑在真机 WebView 里**——签名、风控、登录态、个性化推荐全部由页面自己完成；我们只做一件事：**把遥控器按键翻译成页面操作**。

这个方案的好处是不会因为快手改接口/改签名而失效。

---

## 四、遥控器是怎么接到网页上的

在页面加载完成后注入 `InjectedJs.SCRIPT`，它做三件事：

**1. 精确定位页面控件**（实测 dump 出来的结构）

```
DIV.next-btn          1202,216  32x63    ← 切换按钮容器
 ├─ DIV.prev          1202,216  32x32    ← 上一个
 └─ DIV.next          1202,248  32x32    ← 下一个
DIV.like-btn / DIV.comment / DIV.star / DIV.forward
DIV.qrcode qr-code    1039,457  102x102  ← 登录二维码容器
```

所以上下键 = 点 `.next-btn .next` / `.next-btn .prev`。

**2. 三级兜底**，保证总能切

1. 精确类名点击
2. 按相对坐标 `elementFromPoint` 点击（视口 1280x720）
3. 派发 `ArrowDown/ArrowUp` 键盘事件

点击后 900ms 自检 `<video>.currentSrc` 是否变化，没变就走下一级。

**3. 状态回传原生**

`JsBridge` 每秒上报当前视频地址、登录态；原生显示加载进度、提示条。

---

## 五、工程结构

```
kuaishou-tv/
├── app/src/main/java/com/kstv/player/
│   ├── FeedWebActivity.kt     ★ 主界面：全屏 WebView 推荐流 + 遥控器映射
│   ├── InjectedJs.kt          ★ 注入脚本：切换/暂停/快进/登录/dump
│   ├── JsBridge.kt            ★ JS ↔ 原生桥
│   ├── MainActivity.kt        备用入口：原生话题网格（热点榜 49 话题）
│   ├── PlayerActivity.kt      备用入口：原生 ExoPlayer 播放（无水印直链）
│   ├── SearchActivity.kt      备用入口：粘贴链接/photoId 直接播
│   └── data/                  KsClient / KsApi / KsParser / Models
├── tools/ks_api.py            独立取链工具（零依赖，无需 App）
├── docs/screenshots/          实测截图
├── legacy-yg/                 上一版实现（config.json 驱动），已归档不参与编译
└── dist/kuaishou-tv-1.1.apk
```

### 两条并存的链路

| 链路 | 用途 | 依赖 |
| --- | --- | --- |
| **WebView 推荐流**（默认） | 刷推荐、扫码登录、个性化 | 官方页面自身能力 |
| **原生直链**（备用） | 热点话题、无水印原片播放 | 仅免签名接口 |

原生链路仍然可用（`MainActivity`），通过 `adb shell am start -n com.kstv.player/.MainActivity` 打开，或在代码里加按钮跳转。

---

## 六、重新编译

```powershell
$env:JAVA_HOME    = 'C:\Android\jdk17\jdk-17.0.21.1+2'
$env:ANDROID_HOME = 'C:\Android\sdk'
cd kuaishou-tv
C:\Android\gradle-8.7\bin\gradle.bat assembleRelease --no-daemon
```

| 项 | 版本 |
| --- | --- |
| Gradle / AGP / Kotlin | 8.7 / 8.5.2 / 1.9.24 |
| JDK | 17.0.21.1 |
| compileSdk / targetSdk / minSdk | 34 / 34 / 21 |
| 关键依赖 | media3 1.3.1、okhttp 4.12、coroutines 1.7.3 |

---

## 七、安装

```powershell
adb connect <盒子IP>:5555
adb install -r dist\kuaishou-tv-1.1.apk
```

或 U 盘拷 APK 插盒子安装。装好后在「我的应用」里找 **快手TV**。

---

## 八、实测记录

| 项 | 结果 |
| --- | --- |
| 盒子 WebView 加载快手 PC 站 | ✅ 未触发风控，`hydrated` + `kwai-player-kernel 3.3.33` |
| 打开即播放 | ✅ 进入即自动播放推荐视频 |
| 拿到视频地址 | ✅ `https://k0u73...djvod.ndcimgs.com/upic/.../_b_....mp4` |
| 下键切换 | ✅ @新疆舍木(羊圈) → @DW大大大大伟(1.7万赞) |
| 扫码登录弹窗 | ✅ 「快手APP登录/手机号登录 + 二维码」正常弹出 |
| 视口 | 1280x720 CSS px（设备 1080p） |
| PlaybackException / 崩溃 | ✅ 无 |

---

## 九、排错

| 现象 | 原因 / 处理 |
| --- | --- |
| 打开是白屏或一直转圈 | 盒子 WebView 太老。`adb shell dumpsys webviewupdate` 看版本，低于 Chrome 77 建议升级 WebView（应用宝/系统更新） |
| 上下键切不动 | 快手改了 DOM 类名。按 `D` 键（调试键）把页面结构打到 logcat，看 `RIGHT_BTNS` 里箭头的新类名，改 `InjectedJs.kt` 的 `.next-btn .next` |
| 扫码后没反应 | 登录弹窗没刷新。返回键关掉弹窗重按菜单键 |
| 提示「立即登录」一直在 | 未登录状态不影响刷视频，只是推荐不是个性化的 |
| 视频卡顿 | 盒子软解性能不足。PC 页面用原生 `<video>` 播 mp4，1080p 一般没问题；可尝试关掉其他应用 |

## 十、已知限制

1. **首次打开有 3~5 秒加载**（要下载官方页面 + 初始化播放器内核）。
2. **UI 是快手 PC 网页版布局**，左侧导航/顶栏都在。这是换取"官方推荐+登录"的代价；如需纯 TV 式沉浸，可以再加 CSS 隐藏侧栏。
3. **依赖 WebView 渲染**，低端盒子（1G 内存以下）可能偏慢。
4. 登录态绑在 App 内，卸载即失效。
5. 快手改版会导致控件选择器失效 —— 更新 `InjectedJs.kt` 一个文件即可，备用调试键是 `D`。