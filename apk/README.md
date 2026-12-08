# apk\ 存放规则

**根目录只留最后一版**，历史版本全部在 `history\`。

## 根目录（只有 1 个文件）

| 文件 | 字节 | MD5 | 说明 |
| --- | --- | --- | --- |
| `06-kuaishou-tv-remote-debug-1741-盒子当前版.apk` | 7,200,499 | `B92AEC285CAC3FADB3A70F1C2AC8B08A` | **最后一版**：`com.kstv.player.debug` 1.3（versionCode 4），入口 `FeedWebActivity`，盒子上正在跑的就是它 |

## history\（历史版本 + 设备侧权威副本）

| 文件 | 字节 | MD5 | 时间 | 说明 |
| --- | --- | --- | --- | --- |
| `01-app-debug-1558-v1.0.apk` | 7,178,487 | `E0AF51B0607C…` | 12-07 15:58 | 最早跑通版（首页 + 播放） |
| `02-kuaishou-tv-1.4-release-v1.3.apk` | 5,683,295 | `E2B1EA17062A…` | 12-07 16:30 | release 签名版 `com.kstv.player`（文件名写 1.4，包里为 1.3） |
| `03-kuaishou-tv-top-nav-debug-1641.apk` | 7,154,486 | `913AC67DD64B…` | 12-07 16:41 | 加顶部导航 |
| `04-kuaishou-tv-search-login-debug-1658.apk` | 7,165,697 | `0EE631EE1BE4…` | 12-07 16:58 | 加搜索 + 扫码登录 |
| `05-kuaishou-tv-fit-debug-1724.apk` | 7,199,423 | `7419C7204CCD…` | 12-07 17:24 | 画面适配修正 |
| `device-installed-base-与06同内容.apk` | 7,200,499 | `B92AEC285CAC3FADB3A70F1C2AC8B08A` | — | 从盒子 `/data/app/.../base.apk` 直接拉回的权威副本，**与根目录 06 同一文件内容**（MD5 逐位相同），留作装机校验基准 |

> 也就是说：根目录里**只有一个版本**，历史与备份都在 `history\`。

## 回退到某个历史版本

```powershell
$d = '10.192.34.202:5555'
adb connect $d
adb -s $d install -r "C:\kuaishoutv\apk\history\05-kuaishou-tv-fit-debug-1724.apk"
# 装回最后一版
adb -s $d install -r "C:\kuaishoutv\apk\06-kuaishou-tv-remote-debug-1741-盒子当前版.apk"
```

## 校验

```powershell
Get-ChildItem C:\kuaishoutv\apk -Recurse -Filter *.apk |
  ForEach-Object { "$($_.Name)  $($_.Length)  $((Get-FileHash $_.FullName -Algorithm MD5).Hash)" }
```