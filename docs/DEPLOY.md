# 部署指南

## 一、中继服务器（PHP 共享主机）

1. 确认主机支持 PHP 7.4+ 且允许上传/写入文件。
2. 上传 `server/` 到站点，例如 `https://example.com/relay/`。
3. 编辑 `server/config.php`：
   - `data_dir`：设为 **Web 根目录之外**的可写目录（如 `/home/youruser/relay-data`）。
     若只能放在 Web 根目录下，确保 `.htaccess` 的 `RedirectMatch 404 /\.data` 生效。
   - `poll_timeout`：不超过主机 `max_execution_time`（常见 30s，这里默认 20s）。
   - `require_https`：生产保持 `true`。
4. 用浏览器访问 `https://example.com/relay/index.php?action=status&id=x&password=y`，
   若返回 `{"ok":false,"error":"not registered"}` 说明 PHP 正常工作。

> 共享主机无法运行常驻 TCP 服务，本项目以 HTTP 长轮询替代，因此**不能达到 GotoHttp 的帧率**。
> 若需要低延迟桌面，应使用 VPS + 原生 TCP/WebRTC 中继（不在本项目范围）。

## 二、浏览器主控端

把 `web/` 上传到任意静态站点（可与 server 同源，避免 CORS）。打开 `web/index.html`，
填写中继服务器完整地址（如 `https://example.com/relay/index.php`）。

## 三、Windows 被控端

1. `pip install -r requirements.txt`
2. 运行 `agent.py` 首次会在 `agent.json` 生成 id/密码并在控制台显示。
3. 编辑 `agent.json` 的 `server` 为中继地址。
4. 再次运行，控制台显示"控制 ID / 控制码"。把这两项**告知可信的主控方**。
5. 打包 exe：`build.bat`（见文件内说明）。建议保留控制台窗口以体现"可见/授权"。

## 四、Android 主控端

见 `agent/android/README.md`，用 Android Studio 打开并签名构建。

## 运维与安全

- 定期清理 `data_dir` 中超过 `session_ttl` 的会话目录。
- 不要在多用户共享的公开主机上暴露中继；密码应足够强。
- 不要用于未经授权的设备访问；本项目仅用于你有权限管理的设备。
