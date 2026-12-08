# 构建环境与已知坑（给任何人/任何 agent 看）

> 本机环境**已经全部装好并验证过**（成功编译出 APK、装机、播放）。
> 不要重复下载 JDK / SDK / Gradle，直接按下面用。所有路径都是本机实际位置。

## 一、已安装组件

| 组件 | 位置 | 状态 |
| --- | --- | --- |
| adb | `C:\Android\platform-tools\adb.exe` | 已加用户 PATH |
| JDK 17 | `C:\Android\jdk17\jdk-17.0.21.1+2` | `JAVA_HOME` 已设 |
| Android SDK | `C:\Android\sdk` | platform-34 / build-tools 34.0.0 / platform-tools 齐全 |
| Gradle | `C:\Android\gradle-8.7` | 已解压，`bin\gradle.bat` 可用 |
| 电视盒子 | `10.192.34.202:5555` | 当贝 DBBOX5C / RK356x / Android 11 / 1080p |

## 二、编译（唯一正确的命令）

```powershell
$ws = 'C:\Users\yexingyu\Documents\deepseek-harness\default-workspace'
cd "$ws\kuaishou-tv"

$env:JAVA_HOME         = 'C:\Android\jdk17\jdk-17.0.21.1+2'
$env:ANDROID_HOME      = 'C:\Android\sdk'
$env:ANDROID_SDK_ROOT  = 'C:\Android\sdk'
$env:ANDROID_PREFS_ROOT= "$ws\.android-home"     # 必须，见坑 3
$env:GRADLE_USER_HOME  = "$ws\.gradle"           # 必须，见坑 2
$env:TEMP = "$ws\.tmp"; $env:TMP = "$ws\.tmp"

& C:\Android\gradle-8.7\bin\gradle.bat :app:assembleDebug --no-daemon --console=plain
```

产物：`app\build\outputs\apk\debug\app-debug.apk`（包名 `com.kstv.player.debug`）

安装：

```powershell
adb -s 10.192.34.202:5555 install -r app\build\outputs\apk\debug\app-debug.apk
adb -s 10.192.34.202:5555 shell am start -W -n com.kstv.player.debug/com.kstv.player.MainActivity
```

## 三、五个必须知道的坑（都踩过了）

### 坑 1：`sdkmanager` 永远连不上网

```
Warning: Failed to download any source lists!
```

JVM 侧的 HTTPS 在这个网络里不可用（`maven.google.com` 直接 connect timeout，`dl.google.com` 勉强能通但极慢）。
**SDK 组件是从 `repository2-3.xml` 里解析出官方 zip 直链、用 curl 下载后离线解压的**。
不要试图跑 `sdkmanager --install`，会卡住。

### 坑 2：`GRADLE_USER_HOME` 必须指向工作区

不设会报：

```
Could not initialize native services.
> Failed to load native library 'native-platform.dll'
```

### 坑 3：`ANDROID_PREFS_ROOT` 必须指向工作区

不设会报：

```
Execution failed for task ':app:validateSigningDebug'.
> java.nio.file.AccessDeniedException: C:\Users\yexingyu\.android\debug.keystore.lock
```

### 坑 4：Kotlin daemon 起不来（可忽略但要会救）

```
e: java.nio.file.AccessDeniedException: C:\Users\yexingyu\AppData\Local\kotlin\daemon\...
e: Daemon compilation failed: Could not connect to Kotlin compile daemon
```

Gradle 会自动回退到进程内编译，**通常仍 BUILD SUCCESSFUL**。
但如果紧接着出现一堆莫名其妙的报错：

```
e: Unresolved reference: gson / leanback / coil / R
```

说明增量缓存脏了，删掉 `app\build` 重新全量编译即可（约 2 分钟）。

### 坑 5：maven 仓库只能走阿里云

`maven.google.com` 不可达。`settings.gradle.kts` 里已固定：

```kotlin
maven("https://maven.aliyun.com/repository/google")
maven("https://maven.aliyun.com/repository/public")
maven("https://maven.aliyun.com/repository/gradle-plugin")
```

**不要把 `google()` 加回来**，加了就会卡在依赖解析上几分钟然后失败。

## 四、当前工程状态

- 包名 `com.kstv.player`（debug 带 `.debug` 后缀），UI 是 RecyclerView + 手写焦点态
- 首页：快手热点榜（`visionHotRank`），真实数据，实机验证通过
- 播放：`v.m.chenzhongtech.com/fw/photo/<id>` 的 SSR 页解析 `window.INIT_STATE` → `mainMvUrls` 直链
- Media3 ExoPlayer，RK356x 走 `OMX.rk.video_decoder.avc` 硬解
- 已实机验证：首页 → 点进话题 → 竖屏播放 → 上下切视频 / 左右切话题

详细数据链路见 [TEACHING.md](TEACHING.md)。

## 五、多 agent 协作注意

这个目录之前发生过一次覆盖事故：`com.yg.kstv` 整套代码被换成了 `com.kstv.player`，`build.gradle.kts` 和 `AndroidManifest.xml` 同时被换，导致编译通过但装上去行为不对。

**动手前先确认没有第二个进程在改 `kuaishou-tv/`**；如果两边都要改，按目录分工（例如一方只碰 `data/`，另一方只碰 `ui/`），不要同时改 `build.gradle.kts` 和 manifest。