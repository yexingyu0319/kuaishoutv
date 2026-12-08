# 快手TV × 灯塔TV：两条数据链路的严密对照

> 对照对象（都在同一台盒子上实机跑过）
> - **快手TV** `com.kstv.player.debug` v1.3（`apk/06-kuaishou-tv-remote-debug-1741-盒子当前版.apk`，7,200,499 B，MD5 `B92AEC285CAC3FADB3A70F1C2AC8B08A`）
> - **灯塔TV** `com.example.lanterntv` v0.3.13（LanternTV 官方 release，66.27 MB）
> 盒子：当贝 DBBOX5C / RK356x / Android 11 / arm64-v8a / 1920×1080，adb `10.192.34.202:5555`

---

## 一、一句话结论

| | 快手TV | 灯塔TV |
|---|---|---|
| **本质** | 把**官方 PC 网页**装进 WebView，自己只当遥控器翻译层 | 把**官方网页的私有接口**用原生代码复刻，自己当客户端 |
| **谁算签名** | 网页自己算（`__NS_hxfalcon(sig4)` + `kww`） | App 自己算（`a_bogus`，RC4 + 自定义 base64） |
| **谁渲染** | 网页的 `<video>`（kwai-player-kernel 3.3.33） | 原生 ExoPlayer/Media3 + 本地反代 `MediaProxy` |
| **代码量级** | 12 个 `.kt` / 2,363 行 / 88 KB（外加上游仓库，核心是 15.7 KB 的注入 JS） | 本机提取的 19 个 `.kt` / 6,325 行；上游完整仓库约 1.8 万行，网络层单文件 `DouyinApi.kt` 就有 1,783 行 |

**最关键的差别**：快手TV **没有一行代码去复刻签名**，风险在"网页改版就失灵"；灯塔TV **把签名算法搬进了 App**，风险在"算法变更或 module id 变动就全废"。前者是**寄生在渲染层之上**，后者是**寄生在接口层之上**。

---

## 二、七段链路逐段对照

| 链路环节 | 快手TV | 灯塔TV |
|---|---|---|
| ① 拿到"内容清单" | `POST https://www.kuaishou.com/graphql`，`operationName=visionHotRank` → 49 个话题 / 1,310 个 photoId；推荐流则由网页自己请求 `/new-reco` 的 SSR 与后续 XHR | `GET https://www.douyin.com/aweme/v1/web/channel/feed/?count=20&refresh_index=N…` + `a_bogus` 签名，返回 20 条/批，连续 3 批滚动 |
| ② 身份与风控凭据 | 只需 `did`/`didv`：`GET https://m.kuaishou.com/` 取 `Set-Cookie`（`KsClient.bootstrapCookie`，L65-89）。整套签名由网页自己做 | 五件套：`webid`(19 位数字) / `uifid`(160 hex) / `msToken`(120) / `verifyFp` / `ttwid`（注册 `ttwid.bytedance.com/ttwid/union/register/?aid=6383`），外加 `x-tt-argus`、`sec-ch-ua-*`、`sec-fetch-*` |
| ③ 拿单个作品详情 | `GET https://v.m.chenzhongtech.com/fw/photo/<photoId>` 的 **SSR HTML**，解析内嵌 `window.INIT_STATE`（`KsParser`，L22-41） | 详情字段随 feed 应答一起返回（`DouyinDtos`），评论/弹幕另走 `/comment/list/`、`/danmaku/list|get_v2` |
| ④ 解析出播放地址 | `INIT_STATE` 顶层 key 被**字符位移编码**（样本实测首 key `tusjoh.0sftu0{u0tibsf0x0`，逐字符 -1 还原为 `string` + `/rest/zt/share/w/…`；校验脚本见 `context/tools/verify_claims.js`），故不能按固定路径取值，`deepFindPhoto` 递归深搜同时含 `mainMvUrls` 或 `manifest` 的节点；`mainMvUrls[0].url` = **无水印原片**（host 实测 `v1.kwaicdn.com`，带 `clientCacheKey=<id>_b.mp4`），`manifest.adaptationSet[].representation[]` 给多码率 | `mapVideo`：优先 `video.play_addr_h264.url_list`（盒子解不了 H.265），优先 `https://www.douyin.com/aweme/v1/play/` 形态，**产出 3 条不同 CDN 候选**并要求 `https://` 前缀 |
| ⑤ 取流 / 播放 | 直链直接交给**网页自己的播放器**，App 不碰字节；App 只做 CSS 把 `video` 拉全屏（`InjectedJs.cosmetics`，L270-298：`visibility:hidden` 全站 + `video{position:fixed;z-index:2147483647}`） | 直链交给**本地反代** `MediaProxy`：`ServerSocket.bind(127.0.0.1,0)` + 64 位 hex token（L51-52），`safeUpstream` 强制 https / 非 localhost / 非 IP 字面量，Cookie 只注入 `*.douyin.com`，透传 `Range/If-Range/206/416/ETag`，预取前 **2 MB**（`PREFETCH_PREFIX_BYTES`，L30），断流按 ETag 续传 2 次；再交给 ExoPlayer |
| ⑥ 选路 / 预载 | 无（网页播放器自己处理，`switchVideo` 只负责点 `.next-btn .next`，900 ms 后自检 `src()` 没变就补发方向键） | `MediaRouteSelector`：候选 ≥2 时对前 3 条并发发 `Range: bytes=0-1`，**850 ms 超时**（L19/L38/L75），命中者置顶并把该 host 记为 `preferredHost` **90 秒**（`ROUTE_PREFERENCE_MS`，L20/59-60）；`PlaybackWarmup` 预取下一条，并在硬件 AVC 双实例时用 `standbyPlayer` 预载备用解码器（L23-25） |
| ⑦ 写操作（点赞/收藏/关注/进度） | 全部由网页自己发，App 不参与（用户扫码登录后网页带着自己的 cookie 干） | `DouyinWebTransport`：常驻 1×1 透明 WebView → 等 `webpackChunkdouyin_web` → push 空 chunk 骗到 `webpack require` → `require(599090).v_` 就是抖音网页自己的请求函数（L292-323）→ 页面内 `await request(...)` → `@JavascriptInterface` 回桥；CSRF 另取 `HEAD /service/2/abtest_config/` + `x-secsdk-csrf-request:1` 读 `x-ware-csrf-token` |

---

## 三、快手TV：双通路，但都以"网页"为准

### 3.1 通路 A — 推荐流（WebView 壳，`FeedWebActivity`）

```kotlin
private const val SITE  = "https://www.kuaishou.com"                   // L44
private const val PC_UA = "…Chrome/124.0.0.0 Safari/537.36"            // L45-46
settings.userAgentString = PC_UA                                       // L113
settings.mediaPlaybackRequiresUserGesture = false                      // L112
addJavascriptInterface(bridge, "KsBridge")                             // L126
web.loadUrl(pageUrl())                                                 // L184
```

设计原则写在 `InjectedJs` 的类注释里（L6-8）：

> 不自己复刻推荐算法/签名，只把遥控器按键翻译成页面操作。页面自己会算 `__NS_hxfalcon(sig4)` + `kww`，自己处理登录态与个性化推荐。

注入时机：`onPageFinished` 后 0 / 2500 / 6000 ms 各注一次（L152-154）；注入脚本每 1200 ms 巡检一次 `video.currentSrc`、登录态（`/userId=/` 或 `/passToken=/`）、静音状态，并在识别到「加载失败/刷新重试/网络不给力」时自动点「刷新」（`InjectedJs` L306-345）。
导航白名单：只允许 `https` 且 host 为 `www.kuaishou.com`（指定路径）或 `id.kuaishou.com`，其余一律 `return true` 拦掉（L127-147）。

### 3.2 通路 B — 话题榜 + 原生播放器（`KsApi` / `PlayerActivity`）

- `object KsApi`：`visionHotRank` GraphQL（`KsApi` L30-37、L46-80）→ `Photo`（L83-111）→ 缓存 `LruCache(256)` + **8 分钟 TTL**（L28），因为**直链带时间戳签名会过期**；失败即 `invalidateCookie()` 换 `did` 重试一次。
- 风控识别：`graphql` 返回体 `result == 2` 直接抛 `RiskControlException`（`KsClient` L160-162）。
- 播放：`ExoPlayer.setMediaItem(MediaItem.fromUri(photo.playUrl))`（`PlayerActivity` L262），备用码率 `qualities.firstOrNull { it.url != photo.playUrl }`（L272-274）；`prefetch` 对下一条提前取（`KsApi` L114-122、`PlayerActivity` L253）。

### 3.3 实机证据（本次复跑，`adb logcat`）

```
I KsClient: bootstrap did=web_8d6b424519b961695c127da77f35ad27          ← 通路 B 的 cookie 引导
I FeedWeb : onPageFinished https://www.kuaishou.com/new-reco           ← 通路 A 的页面
I FeedWeb : console: hydrated
I FeedWeb : console: %c kwai-player-kernel %c 3.3.33                   ← 网页自带播放器内核
I KsWeb   : DUMP url=https://www.kuaishou.com/new-reco title=精彩推荐 video=no vw=1280 vh=660
I FeedWeb : console: TV_LAYOUT header=navbar ks-tv-web-toolbar video=
I FeedWeb : console: Uncaught SecurityError: Failed to register a ServiceWorker…（屏蔽第三方 SW，无害）
```

### 3.4 样本证据（`samples/`）

- `graphql-visionHotRank-响应.json`：`result=1`，**49 个话题 / 1,310 个 photoId**
- `graphql-visionVideoDetail-响应.json`：`{"result":2,"error_msg":null,"request_id":"796625344199747416"}` —— 这是**风控命中**的原始回执；`KsClient` L160-162 正是拿 `result==2` 判 `RiskControlException`，也是作品详情必须绕开 `visionVideoDetail`、改抓 SSR 页的直接原因
- `ssr-INIT_STATE-响应.json`：`mainMvUrls` / `manifest` / `clientCacheKey` / `adaptationSet` / `qualityLabel` 全部命中；首个 mp4 形如 `https://v1.kwaicdn.com/upic/2026/12/07/02/BMjAy…=_b_B653208d…`

### 3.5 已装 APK 的字符串取证（`context/tools/scan_apk_strings.js`，解压 entry 后按字节搜）

| 标记 | classes3.dex（WebView 壳） | classes4.dex（原生通路） |
|---|---|---|
| `__ksTv` / `KsBridge` / `ks-tv-clean` / `new-reco` | 19 / 2 / 8 / 3 | — |
| `FeedWebActivity` | 86 | — |
| `visionHotRank` / `chenzhongtech` / `INIT_STATE` / `kuaishou.com/graphql` | — | 7 / 3 / 5 / 1 |

→ 盒子上这一版**两条通路都在**：推荐流走 WebView，话题榜与点播走原生。

---

## 四、灯塔TV：接口层复刻 + 本地反代

### 4.1 分层

| 层 | 文件 | 职责 |
|---|---|---|
| 读接口 | `network/DouyinApi.kt`（1,783 行） | OkHttp 直连 `https://www.douyin.com/aweme/v1/web/*`，`${params.sign(signer)}` 拼 `a_bogus` |
| 写接口 | `network/DouyinWebTransport.kt` | 透明 WebView 里借 `require(599090).v_` 发请求 |
| 签名 | `network/AbogusSigner.kt` + `SignedParams.kt` | `aid=6383`；`…&a_bogus=<urlencoded>`，含时间与请求计数器，**每请求重算不可缓存** |
| 身份 | `data/DeviceIdentityStore.kt` + `data/SessionCookie.kt` | webid/uifid/msToken/verifyFp/ttwid；登录态识别 `sessionid|sessionid_ss|sid_tt|sid_guard` |
| 取流 | `MediaProxy.kt` / `MediaRouteSelector.kt` / `PlaybackWarmup.kt` | 本机反代、选路、预热 |

### 4.2 请求伪装（`DouyinApi` L1315-1328）

```
User-Agent: <Chrome/131 Win32>
Referer:    https://www.douyin.com/<按业务变>
Origin:     https://www.douyin.com
uifid:      <identity>
x-tt-argus: 1
sec-fetch-site/mode/dest, sec-ch-ua-mobile:?0, sec-ch-ua-platform:"Windows", priority, pragma, cache-control
Cookie:     <stored + ttwid + msToken + s_v_web_id …>
```

### 4.3 实机证据（本次复跑）

```
I LanternPlayback  : runtime warmup elapsedMs=1339
I LanternHttpTiming: live position=0  prepareMs=67  protocol=h2  responseWaitMs=1319 httpMs=1815
I LanternHttpTiming: live batch=1/3 received=20 total=20 elapsed=2260
I LanternHttpTiming: recommend batch=1/3 received=20 total=20 elapsed=4293
I LanternHttpTiming: recommend position=2 httpMs=2476 protocol=h2
```

**对照要点**：灯塔TV 的**列表与取流**全程是**原生 HTTP/2 直连抖音**（日志里没有任何 WebView 页面加载）；只有**写操作**（点赞/收藏/关注/进度）例外——那部分走常驻透明 WebView，借抖音网页自己的请求层发（见第三节链路 ⑦）。快手TV 的推荐流相反：从页面加载到播放全程都在 WebView 里，`onPageFinished https://www.kuaishou.com/new-reco` + 网页播放器内核日志。

---

## 五、结构性差异（不是实现细节，是架构取向）

1. **签名归属权**
   - 快手TV：签名在**对方的 JS 里**。App 天然拿到"最新算法"，但只对**页面能做的事**有效——想直接批量拉接口就做不到（`KsApi` 之所以只用 graphql + SSR 两条，是因为 `visionVideoDetail` 常被风控）。
   - 灯塔TV：签名在**自己手里**，可以任意组装接口（feed/评论/弹幕/合集/搜索/直播），但每次抖音改算法或改 `webpack module id` 就要重写。

2. **失败面**
   - 快手TV 的失败是**整页级**：页面改版、UA 策略、ServiceWorker 限制、首屏 22 s 没视频就 reload（`FeedWebActivity` L187-192）；注入脚本有 900 ms 自检与 1200 ms 巡检做兜底。
   - 灯塔TV 的失败是**接口级+时间敏感级**：`a_bogus` 吃本机时间（盒子 RTC 偏几分钟就全量 401 / 空 body，排查先 `adb shell date`）；直链是短时效签名 URL，过期必须重拉 feed。

3. **播放字节的归属**
   - 快手TV：字节由网页 `<video>` 直接向 CDN 拉，App 只做 CSS 全屏（`position:fixed` + `visibility` 遮蔽）。没有反代、没有 Range 管理、没有续传——也就没有"起播 2 MB 预取"这种优化空间。
   - 灯塔TV：字节必须过 `MediaProxy`，换来的是：Set-Cookie 不外泄、m3u8 分片重写（`/{token}/{routeId}`）、ETag 续传、预取、standby 解码器。代价是多一层 socket 与一次 token 校验。

4. **身份的可迁移性**
   - 快手TV 的登录态躺在 WebView 的 `app_webview/`（22.9 MB Cookie/LocalStorage），换设备就要重新扫码。
   - 灯塔TV 身份是**自造**的（`DeviceIdentityStore`），cookie 与 `ttwid` 可随 App 迁移，但**登录态**（`sessionid` 系列）仍然要扫码，且 `SessionCookie` 会做指纹（`loginSessionFingerprint`，SHA-256）防串号。

5. **写操作**
   - 快手TV：不实现，交给网页。
   - 灯塔TV：必须借网页的 `require(599090).v_` 才敢写（点赞/收藏/关注/进度），否则 secsdk 签名过不去——这等于承认"写路径还是得寄生网页"。

6. **可移植性**
   - 快手TV 的注入脚本强绑快手 DOM（`.swiper-feed .swiper-slide-active video`、`.next-btn .next`、`.header-container`），改版即挂；
   - 灯塔TV 的解析强绑抖音字段（`play_addr_h264`、`aweme_id`、`hls_pull_url_map`），字段改名即挂。
   - 两者**同构风险**，只是绑定层不同：一个绑 UI 结构，一个绑 JSON schema。

7. **合法性/风控姿态（技术事实层面）**
   - 快手TV 的流量形态与"PC 浏览器访问官网"**几乎无法区分**（真实 WebView、真实 UA、真实指纹、真实 ServiceWorker 尝试），风控侧看到的是一个浏览器。
   - 灯塔TV 是**伪造指纹的原生客户端**，`webid/uifid/msToken` 皆为随机生成，一旦抖音做设备指纹一致性校验（`uifid` 与 TLS/JA3、`msToken` 与行为序列交叉验证），就会被识别为"非浏览器"。这也是它必须移植 `a_bogus` 的原因——它在假装一个并不存在的浏览器。

---

## 六、如果要互相取长补短

| 从灯塔TV 借给快手TV | 从快手TV 借给灯塔TV |
|---|---|
| 直链**预取与选路**（3 候选 + 850 ms Range 探测）：话题榜点播目前只试一条，`qualities` 只在失败时兜底 | **话题/榜单类入口**：灯塔TV 只有抖音推荐+直播，缺"话题聚合"这种低成本高稳定的入口（快手侧 `visionHotRank` 一条 GraphQL 就出 1,310 条 id） |
| **断流续传**（ETag 作 validator）：快手点播现在没有续传，切后台回来重头拉 | **CSS 级瘦身/遥控翻译层**思路：灯塔TV 的遥控是原生焦点树，做一层 DOM 级兜底会更抗改版 |
| **直链 TTL 与失效重取**已实现（8 分钟），但可用 `validator` 判断是否真的失效 | **多 CDN 候选 + host 粘性**都已实现（`preferredHost` 90 秒，`MediaRouteSelector` L20/59-60），可改进的是把 90 秒固定窗口改成按起播成功率自适应延长/失效（快手侧这套完全没有，只有单条直链 + `qualities` 兜底） |

---

## 七、证据索引

| 证据 | 位置 |
|---|---|
| 快手 GraphQL 真实响应（49 话题 / 1,310 photoId） | `samples/graphql-visionHotRank-响应.json` |
| 快手 SSR `INIT_STATE` 真实响应（mainMvUrls / manifest / clientCacheKey） | `samples/ssr-INIT_STATE-响应.json` |
| 快手源码：会话引导、GraphQL、SSR 抓取 | `src/kuaishou-tv/app/src/main/java/com/kstv/player/data/KsClient.kt` L65-165、`KsApi.kt` L30-122 |
| 快手源码：`INIT_STATE` 解析与多码率 | `KsParser.kt` L21-169 |
| 快手源码：WebView 壳与注入 | `FeedWebActivity.kt` L44-192、`InjectedJs.kt` L6-345 |
| 灯塔源码：签名与参数 | `lantern-src/network/AbogusSigner.kt` L313、`SignedParams.kt` |
| 灯塔源码：接口与头伪装 | `lantern-src/network/DouyinApi.kt` L101、L1006-1015、L1315-1328、L1379-1386、L1739 |
| 灯塔源码：写通道 | `lantern-src/network/DouyinWebTransport.kt` L292-327 |
| 灯塔源码：本地反代与选路 | `lantern-src/MediaProxy.kt` L30-52、`MediaRouteSelector.kt` L19-98 |
| 实机日志 | 本文第三、四节（本次复跑，adb `10.192.34.202:5555`） |
| APK 通路取证 | `context/tools/scan_apk_strings.js` 输出（classes3/classes4 dex 标记分布） |

> 复跑命令（可重放）：
> ```
> adb logcat -c; adb shell am start -W -n com.kstv.player.debug/com.kstv.player.MainActivity
> adb shell am start -W -n com.kstv.player.debug/com.kstv.player.FeedWebActivity
> adb shell am start -W -n com.example.lanterntv/com.dongpiandi.douyintv.LanternActivity
> ```