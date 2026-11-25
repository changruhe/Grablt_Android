# 取片（安卓版）— 小红书 / 抖音 / 微博 下载器

与 iOS 版功能一一对应的安卓实现：粘贴分享文案 → 自动提取 → 视频（最高清晰度）/ 图片 / Live Photo 存入相册。纯本机运行，无后端。支持小红书 / 抖音 / 微博 / 快手。

- **APK**：`GrabIt-android-v1.1.0-debug.apk`（debug 签名，直接安装即可，不限 7 天）
- 当前版本：v1.1.0（新增登录功能：底部工具栏「登录/取片」，四平台品牌色登录按钮 + 注销；小红书登录后走桌面版无水印原图链路，失败自动回退；v1.0.6 实际分辨率显示；v1.0.5 小红书高清图；v1.0.4 快手；v1.0.3 微博短视频）
- **系统要求**：Android 10（API 29）及以上，面向 **Android 17（API 37）** 开发
- **技术栈**：Kotlin + Jetpack Compose + Material 3（官方按钮 / 文本框样式），OkHttp

## 安装

把 APK 传到手机（微信/QQ 文件、数据线、adb 均可），点击安装，允许「安装未知来源应用」即可。

命令行安装：
```
adb install -r GrabIt-android-v1.1.0-debug.apk
```

## 功能对齐（与 iOS 版一致）

| 功能 | 说明 |
|---|---|
| 粘贴并识别 | 文本框为空时自动读剪贴板；有内容则直接识别；按下收起键盘 |
| 清空 | 同时清文本、解析记录、缓存 |
| 小红书 | 解析分享页，视频优先网页流（无水印），实况图识别为 Live Photo |
| 抖音 | 纯 HTTP：注册 ttwid → 分享页 SSR 内嵌作品数据 → 无水印 play 接口（1080p 优先）；图集按图片保存（抖音实况视频需签名接口，安卓端保存为静态图） |
| 微博 | 访客授权 + statuses/show；短视频（video.weibo.com/show?fid=）走 PC 组件接口 Component_Play_Playinfo，按分辨率取最高 |
| 快手 | 分享页 SSR（INIT_STATE 内嵌 photo 节点），manifest 多清晰度取最高 |
| Live Photo | 安卓等价实现 **Motion Photo**（JPEG 内嵌 MP4 + XMP），Google 相册 / 三星相册等可识别为动态照片；静图过小时用视频首帧，视频超 3 秒自动裁剪 |
| 保存位置 | 视频 `Movies/取片`，图片与动态照片 `Pictures/取片`（无需存储权限） |
| 打开相册 / 打开微信 | 仅在全部素材处理完成后显示，位于卡片右下 |
| 缓存 | 素材入相册后自动删除临时文件 |

## 实测（Android 17 模拟器，API 37）

6 条链接、13 个素材全量回归：`saved=13 failed=0`，全程约 65 秒
- 抖音 ×3（视频、图集、用户实测链接）→ 全部成功（纯 HTTP，单条约 3 秒）
- 小红书 Live Photo ×3、视频 ×1 → 成功
- 微博图文 ×6 → 成功

JVM 单测 7/7 通过（含三平台真实链接解析）。

## 开发 / 构建

工具链全部在项目目录内的 `.tools/`（便携 JDK 17、Gradle、Android SDK），**不依赖也不修改系统 Java / Maven 配置**。

```
source .tools/env.sh          # 仅当前 shell 临时设置 JAVA_HOME 等
gradle assembleDebug          # 产物：app/build/outputs/apk/debug/app-debug.apk
gradle testDebugUnitTest      # JVM 单测（含三平台真实链接解析）
```

调试自测（自动跑多条链接并打印结果）：
```
adb shell am start -S -n com.changruhe.grabit/.MainActivity --es GRABIT_AUTOTEST '链接1|链接2'
adb logcat -s GrabItAutotest
```

## 目录

```
download_video_android/
├── app/src/main/java/com/changruhe/grabit/
│   ├── MainActivity.kt / GrabViewModel.kt
│   ├── ui/        HomeScreen.kt（Compose UI）、Theme.kt、ImageLoader.kt
│   └── data/      LinkParser / XhsService / DouyinService(纯 HTTP) / WeiboService / KuaishouService
│                  Downloader / GallerySaver(MediaStore + MotionPhoto) / CacheManager
├── app/src/test/  JVM 单测
├── .tools/        便携工具链（已 gitignore）
└── GrabIt-android-v1.1.0-debug.apk
```
