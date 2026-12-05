# Game4 掌机

Android 9 及以上的 ARM64 模拟器。安装 `Game4-Android.apk` 即可打开游戏库，点游戏启动。右上角的加号可导入游戏 ROM 和核心系统文件，星标用于收藏。游戏内点暂停或按系统返回键，选择「保存进度」可新建多个即时存档，也可确认覆盖已有存档。「读取进度」按保存时间列出当前游戏的存档，升级前的进度显示为「旧版存档」。

原生 Java 界面通过 JNI 调用 libretro 核心。画面使用 SurfaceView 和 ANativeWindow，音频使用 AAudio。游戏库进程和模拟器进程分开运行。

| 平台 | 核心 |
| --- | --- |
| FC | FCEUmm |
| SFC | Snes9x |
| Mega Drive | Genesis Plus GX |
| GB、GBC | Gambatte |
| GBA | mGBA |
| 街机 | FinalBurn Neo |
| PlayStation | PCSX-ReARMed |

卡带支持单个镜像及单游戏 ZIP。街机 ZIP 保留原文件名，内置《1942》使用独立 ROM 集。PlayStation 支持单文件镜像；不同游戏和 ROM 版本的兼容性取决于核心。导入时可确认平台。导入的游戏及存档位于应用私有目录。

APK 随附的 BIOS 会在启动游戏时自动就位。额外的 BIOS 可通过「+」→「核心系统文件（BIOS）」导入到对应平台。分包 ROM 的配套压缩包按普通街机游戏导入，保留原文件名。FBNeo 会查找已导入和同步的街机包，并在启动画面报告缺失或不匹配的文件。

## 双人联机

房主点游戏行右侧的「联机」，选 Wi‑Fi 或蓝牙创建房间。另一台在游戏库顶部点扫码按钮，扫描房主屏幕上的二维码。已拥有相同 ROM 就直接入房，缺少时会从房主下载，校验完成后自动入房。Wi‑Fi 需要两台设备处于同一局域网，可使用手机热点。蓝牙首次连接时，两边确认 Android 的配对请求。

联机入口适用于 FC、SFC、Mega Drive 和街机。具体玩法取决于游戏是否支持双手柄。每局从游戏启动画面开始，任一方打开暂停菜单时双方都会暂停。扫码需要相机权限。

「服务器创建房间」通过 Colyseus 转发游戏输入和房间聊天。房主输入两台设备都能访问的地址（例如电脑局域网地址加端口 2567），另一台设备扫码加入。双方需要已有相同的 ROM 和模拟器核心。聊天入口位于游戏暂停菜单。请参阅 [Colyseus 单机和集群部署](server/colyseus/README.md)。

房主可设置「输入超时（毫秒）」，默认 5000，范围 1000–60000。另一台用新版应用扫码后沿用房主设置。对战中如果暂时收不到下一帧输入，游戏会等待并在输入到达后继续。超过设置的时限会结束本局。

## 同步游戏

在游戏行选择「同步」，或在「联机」菜单选择「同步游戏」，再选择 Wi‑Fi 或蓝牙发送。接收方从游戏库顶部扫码。同步完成后可在游戏库找到游戏。传输中断会尝试重连，之后也可点击「重试」或重新扫码，继续下载同一 ROM。同步包含游戏文件。

## 构建

本机使用 Windows、Python 3.12、JDK 21、Android SDK Platform 36、Build Tools 36.0.0 和 NDK r27d。构建脚本从相邻的 game4 项目读取索引和截图，从 ROM 目录选取 12 款内置游戏。首次构建缺失核心时，从 Libretro Buildbot 的 Android ARM64 目录下载。已下载的核心位于 `vendor/arm64-v8a`。

从 GitHub 克隆后，构建前需要准备 game4 的 `games.json` 和 `thumbs/`、本地 ROM、`--pal` 指定的 DOS 版《仙剑奇侠传》目录，以及 `vendor/artwork/thumbs.json` 和 `vendor/artwork/thumbs.pack`。预览图包由 `tools/pack_art.py` 读取本地游戏素材生成，也可以从已有本地构建环境复制。

构建会打包本机 `vendor/system/<核心名>/` 下的系统文件。例如要让 Neo Geo 游戏直接启动，将与当前 FBNeo 核心匹配的 `neogeo.zip` 放到 `vendor/system/fbneo/`。这些本机文件由 Git 忽略。

```powershell
$env:ANDROID_NDK_HOME = 'D:/tmp/game4-native-tools/android-ndk-r27d'
py -3.12 build.py --game4 D:/AI/game4 --roms D:/game/模拟器
adb install --no-incremental -r Game4-Android.apk
```

APK 使用本机生成的开发签名。构建脚本支持通过 `ANDROID_HOME` 指定 SDK。安装覆盖更新时需使用相同签名。
