# Remote-Relay 远程控制

一个可在 **PHP 共享主机** 上运行的远程支持工具：**浏览器主控端 + 被控端 + HTTP 中继**。
功能对标 GotoHttp 的核心用法（B2C 浏览器控制、内网穿透、数据中继），但为**原创实现**。

```
   主控端(浏览器 / APK) ──HTTP──▶ PHP 中继服务器 ◀──HTTP(长轮询)── 被控端(Windows/Mac/Linux)
       发指令 / 取结果            信令 + 数据转发            截屏 / 输入 / 文件 / 终端
```

## 功能

| 功能 | 状态 |
|------|------|
| 浏览器控制（无需安装主控端，任意系统） | ✅ |
| 远程桌面画面（自适应缩放、触屏 Pointer 事件） | ✅ |
| 鼠标 / 键盘控制（含触屏手势） | ✅ |
| 文件传输（双向，base64 经 HTTP 中继） | ✅ |
| 剪贴板同步（读 / 写） | ✅ |
| 远程终端（Shell 命令与输出） | ✅ |
| 双端沟通（聊天消息） | ✅ |
| 系统信息查看 | ✅ |
| 远程黑屏 / 恢复 | ✅ |
| 网络唤醒 WOL | ✅ |
| 无人值守模式（设备所有者主动开启固定控制码） | ✅ |
| Android 控制端 APK（WebView 壳，运行时配置服务器） | ✅ 源码 + Actions 自动构建 |
| 多平台被控端（Windows / macOS / Linux，Python） | ✅ |

## 目录

| 路径 | 说明 |
|------|------|
| `server/` | 中继服务器（PHP 单文件 API），部署到共享主机 |
| `web/` | 浏览器主控端，部署为静态站点 |
| `agent/windows/` | 被控端源码 + `requirements.txt` + `build.bat`（PyInstaller→exe） |
| `agent/android/` | Android 主控端 WebView 工程（含 Gradle Wrapper） |
| `docs/` | 协议、部署、安全模型 |
| `tests/` | 协议集成测试（Node） |
| `.github/workflows/` | `ci.yml` 跑测试；`build-apk.yml` 自动构建并上传 APK |

## 与 GotoHttp 的差异（务必了解）

1. **不是逐字节克隆**：GotoHttp 是商业闭源软件，本项目是原创的对等实现，不复制其专有协议/代码。
2. **共享主机的限制**：共享主机只能跑"请求-响应"，不能跑常驻 TCP 服务器。本项目用 **HTTP 长轮询**
   做中继，能穿透、能传数据，但延迟高于原生 TCP，不适合高帧率桌面。
3. **显式授权模型**：被控端启动时会**显示** ID 与控制码，必须由被控方主动告知才能连接；
   连接时被控端可见活动。**不包含**静默运行、绕过杀软、注册表/服务持久化、键盘记录等滥用特性。
4. **二进制文件**：仓库只存源码；exe/apk 由 GitHub Actions 自动构建，并在 Actions 运行页的
   Artifacts 中提供（`remote-relay-agent-exe` / `remote-relay-apk`）。本工作区 `dist/` 目录下已
   存放本次构建产物：
   - `dist/remote-relay-agent.exe` —— Windows 被控端（PyInstaller 单文件，保留控制台窗口以显示 ID/控制码）
   - `dist/remote-relay-controller.apk` —— Android 主控端（WebView 壳，debug 签名，运行时填写主控端地址）

   > APK 使用 debug 签名，仅用于测试/自签名分发；正式发布请用自己的 keystore 重新签名。

## 快速开始

1. 把 `server/` 上传到 PHP 共享主机（PHP 7.4+，可写目录）。修改 `server/config.php` 的 `data_dir`
   指向 Web 根目录之外的可写目录。确认已开启 HTTPS。
2. 把 `web/` 上传到静态站点（建议与 server 同源）。主控端填入中继服务器地址。
3. Windows 被控机：`pip install -r requirements.txt`，编辑 `agent.json` 的 `server`，运行 `agent.py`
   （或打包成 exe）。控制台会显示 **控制 ID** 和 **控制码**。
4. 主控端（浏览器或 APK）打开 `web/index.html`，输入 ID + 控制码即可连接。
5. 无人值守：把 `agent.json` 的 `unattended` 设为 `true` 并设置固定 `password`，由设备所有者自行决定。

详细见 `docs/DEPLOY.md` 与 `docs/PROTOCOL.md`。

## 自动构建

- 推送到 `main` 时，`ci.yml` 运行协议测试；`build-apk.yml` 构建 Release APK 并上传为 Artifact
  （在 Actions 运行页下载）。也可在 Actions 页手动触发 `workflow_dispatch`。

## 安全

- 全程 HTTPS（生产强制）；会话有随机 token；ID 与密码均校验；队列有大小/条数上限。
- 仅用于你有权限管理的设备，不要用于未经授权的访问。
