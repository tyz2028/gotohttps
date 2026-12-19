# 中继协议（HTTP）

所有请求发往 `server/index.php`，`POST`（`application/x-www-form-urlencoded`）或 `GET` 均可。
响应统一为 JSON：`{ "ok": true, ... }` 或 `{ "ok": false, "error": "..." }`。

## 概念

- **id**：控制 ID，字母数字下划线连字符，≤64 字符。被控端生成。
- **password**：控制码，≥6 字符。被控端生成。主控端凭 id+password 连接。
- **token**：被控端注册时服务器下发的随机串，被控端发指令结果时需带上，防止冒用被控端身份。
- **seq**：单调递增序号。指令队列 `cmd_seq`、结果队列 `res_seq`。客户端用 `after_seq` 增量拉取。

## 接口

| action | 调用方 | 关键参数 | 返回 |
|--------|--------|----------|------|
| `register` | agent | id, password, version, os | token, id |
| `heartbeat` | agent | id, password, token | server_time |
| `poll` | agent | id, password, token, after_seq | command（长轮询，最多 config.poll_timeout 秒）或 null |
| `command` | controller | id, password, type, payload | seq |
| `result` | agent | id, password, token, type, payload | seq |
| `fetch` | controller | id, password, after_seq | items[] |
| `status` | controller | id, password | online, last_seen, os, version |
| `unregister` | agent | id, password, token | ok |

## 指令类型（controller → agent）

| type | payload(JSON) | 说明 |
|------|---------------|------|
| `stream_start` | `{quality, fps}` | 开始推送屏幕帧 |
| `stream_stop` | `{}` | 停止推送 |
| `screen_req` | `{quality}` | 请求一帧 |
| `mouse` | `{action:move/down/up/scroll, x, y, button, delta}` | 鼠标 |
| `key` | `{action:down/up, key, code}` | 键盘 |
| `clip_set` / `clip_get` | `{text}` / `{}` | 剪贴板 |
| `file_put` / `file_get` | `{path, data}` / `{path, name}` | 文件传输（base64） |
| `shell` | `{command}` | 远程终端命令 |
| `chat` | `{text}` | 双端沟通消息 |
| `sysinfo` | `{}` | 请求系统信息 |
| `blank` | `{on: bool}` | 远程黑屏 / 恢复 |
| `wol` | `{mac}` | 网络唤醒魔术包 |

## 结果类型（agent → controller）

`screen`(`{data:base64jpeg,w,h}`)、`clip`(`{text}`)、`file`(`{name,data}`)、
`ack`(`{text}`)、`error`(`{text}`)、`shell_out`(`{text,code}`)、`chat_ack`(`{text}`)、
`sysinfo`(`{platform,system,release,machine,node,user,screens}`)。

## 存储

每个 id 对应 `data_dir/<sha256(id)[:32]>/`：`meta.json`（哈希密码、token、seq、在线时间）、
`cmd.json`、`res.json`、`lock`。用 `flock` 保证读-改-写原子性。共享主机无数据库也可运行。
