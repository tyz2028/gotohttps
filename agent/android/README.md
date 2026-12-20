# Android 控制端

这是一个 **WebView 壳工程**：把浏览器主控端（`web/index.html`）装进一个 APK，
这样在手机上也能像 GotoHttp 那样"有浏览器即可控制"。

## 构建（在你自己的机器上）

本环境没有 Android SDK / JDK，无法在此产出已签名的 APK。请在装有 Android Studio 的机器上：

1. 用 Android Studio 打开本项目目录（`agent/android/`）。
2. 把 `MainActivity.java` 里的 `CONTROLLER_URL` 改成你托管 `web/index.html` 的 HTTPS 地址。
3. `Build > Generate Signed Bundle / APK`，用自己的 keystore 签名（发布必须签名）。
4. 输出：`app/release/app-release.apk`。

> 仅 debug 构建时可直接 `./gradlew assembleDebug` 得到 `app-debug.apk`（用默认 debug 签名）。

## 说明

- 该 APK 是 **主控端**（控制别人）。安卓作为 **被控端** 需要 `AccessibilityService` 来注入点击/按键，
  属于另一套实现，且 Google Play 对无障碍服务有严格审核；本项目暂不包含，避免被滥用。
- 控制端所有功能（画面、鼠标、键盘、文件、剪贴板）都复用同一套 Web 页面，无需重复开发。


## 安卓被控端（`agent/` 模块）

`agent/android/agent/` 是安卓被控端，协议与 Windows 被控端一致：

- 默认中继地址已设为 `https://yc.angid.eu.org/index.php`
- MediaProjection 截屏推流（需在应用内点“授予截屏权限”）
- 无障碍服务用于派发触摸/滑动
- 集成 Shizuku（ADB 级权限）：支持按键/文本输入、远程终端、黑屏/唤醒、Shizuku 截屏兜底
- 支持文件传输、剪贴板、系统信息、聊天、WOL 等指令

构建：`./gradlew :agent:assembleRelease`，产物在 `agent/build/outputs/apk/release/`。
