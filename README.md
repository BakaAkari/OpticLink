<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="88" alt="OpticLink">
</p>

<h1 align="center">OpticLink</h1>

<p align="center"><strong>一部手机，管理富士和松下相机。</strong><br>
蓝牙遥控快门，关掉相机慢慢选片，重连只导入选中的原图。</p>

<p align="center">
  <a href="https://github.com/BakaAkari/OpticLink/releases/latest"><strong>下载最新版 APK</strong></a> ·
  <a href="#支持哪些相机">查看兼容性</a> ·
  <a href="https://github.com/BakaAkari/OpticLink/issues">反馈问题</a>
</p>

<p align="center">Android 9 及以上 · FUJIFILM · Panasonic LUMIX</p>

## 从拍摄到分享

**01　切换相机，不用切换 App**<br>
点顶部机身名称，在已配对的相机间切换。每台相机有独立的相册缓存、待导入清单和下载目录。一次操作一台，换机后不混片。

**02　按快门，不必先等 Wi-Fi**<br>
启动时扫描已配对的机身，能确认开机状态时尝试自动连接蓝牙。只想自拍或拍长曝光，直接用手机当快门线。需要看图或实时取景时再连接 Wi-Fi。查看大图、返回相册、切回拍摄时尽量复用已有连接。

**03　相机关了，选片继续**<br>
联机浏览一次，让手机缓存目录和缩略图。离线时可以标星、长按多选、加入待导入。下次联机核对存储卡，只下载还缺的选片。也可以开启「自动导入新照片」，在建立首轮目录后同步新增影像。

> 离线缓存标有「未核对」。相机里删掉的照片，会在下一次完整读卡后从缓存和待导入清单中移除。已导入的原片仍在手机系统相册里。目录读取中断时保留上次记录。

**04　旅行拍摄，让手机记录位置**<br>
支持后台 GPS 轨迹记录。富士可开启「相机定位」，松下兼容机身可通过蓝牙请求手机位置。断开相机后仍可用「离线 GPS 轨迹」记录行程，之后按拍摄时间为已导入的照片补写 EXIF，或导出 GPX。

使用前请校准相机时间和时区，并按系统提示授权定位。实时同步需要相机支持且保持连接，后台记录受系统省电策略影响。分享原图前请检查是否要保留位置。

**05　手机上直接出片**<br>
从系统相册选图，裁剪、旋转、调曝光、套用胶片风格、添加边框，再分享给朋友。无需先把整张卡拷到电脑。

## 支持哪些相机

| 实测机型 | 已在真机上验证 |
| --- | --- |
| FUJIFILM GFX100S II | 双卡目录核对、缩略图与大图浏览、相册与拍摄页面切换 |
| Panasonic LUMIX DC-TX3 | 蓝牙快门、Wi-Fi 实时取景与拍摄、离线选片、重连导入原图 |

两种品牌共用选片和导入流程。取景、调参、RAW 传输和定位能力因机型、固件及连接方式而异。其他机型欢迎试用，尚未逐台验证。

### 连接要等多久？

从发起 Wi-Fi 联机到相册可用，GFX100S II 三次实测约 **10–11 秒**（双卡共 1 项），TX3 测试中约 **9–15 秒**（少量照片）。这是小目录实测，首次配对、系统弹窗、大容量卡和无线干扰都会影响耗时。TX3 从回放切回蓝牙遥控时，首次快门可能延迟数秒。

## 第一次使用

1. 在 [Releases](https://github.com/BakaAkari/OpticLink/releases/latest) 下载以 `.apk` 结尾的安装包，按 Android 提示安装。
2. 打开相机并进入配对模式。在 OpticLink 里点「添加相机」，允许附近设备权限，按机身提示完成配对。
3. 试拍可从「拍摄」开始。要看照片，进入「相册」并按提示加入相机 Wi-Fi。相机热点可能无法上网，分享时可先断开。

遇到兼容问题？欢迎 [提交 Issue](https://github.com/BakaAkari/OpticLink/issues/new)，附机型、固件版本、手机型号、Android 版本和复现步骤。请遮盖序列号、热点密码、配对二维码和 GPS 坐标。

<details>
<summary>从源码构建</summary>

使用 JDK 21、Android SDK 36 和 Build Tools 35.0.0。在项目根目录运行：

```sh
./gradlew testDebugUnitTest :app:assembleDebug
```

调试包输出到 `app/build/outputs/apk/debug/`。构建调试包无需发布签名密钥。

</details>

OpticLink 是独立开发的第三方 Android 应用，与富士、松下无官方关联。
