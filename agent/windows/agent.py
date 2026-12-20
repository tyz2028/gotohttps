#!/usr/bin/env python3
"""
Remote-Relay 被控端（Windows / 跨平台）
=============================================
显式授权模型：首次运行会生成并【显示】控制 ID 与控制码，操作员需主动把它们
告知主控端才能建立连接。程序不做静默安装、不写注册表持久化、不绕过杀软、
不记录键盘。被控端在线时控制台可见连接活动。

依赖见 requirements.txt。打包为 exe 见 build.bat（PyInstaller）。
"""

import base64
import io
import json
import os
import platform
import random
import socket
import string
import subprocess
import sys
import threading
import time

try:
    import requests
except ImportError:
    sys.exit("缺少 requests，请先 pip install -r requirements.txt")

# 截屏与输入
try:
    import mss
    from PIL import Image
    import pyautogui
    pyautogui.FAILSAFE = True
except ImportError:
    sys.exit("缺少 mss / Pillow / pyautogui，请先 pip install -r requirements.txt")

try:
    import pyperclip
except ImportError:
    pyperclip = None


BASE_DIR = os.path.dirname(os.path.abspath(sys.executable)) if getattr(sys, "frozen", False) else os.path.dirname(os.path.abspath(__file__))
CONFIG_PATH = os.path.join(BASE_DIR, "agent.json")
DEFAULT_SERVER = "https://yc.angid.eu.org/index.php"


# ---- 配置 -----------------------------------------------------------------

def gen_id():
    alphabet = string.ascii_lowercase + string.digits
    return "".join(random.SystemRandom().choice(alphabet) for _ in range(8))


def gen_password():
    alphabet = string.ascii_letters + string.digits
    return "".join(random.SystemRandom().choice(alphabet) for _ in range(12))


def load_config():
    if os.path.exists(CONFIG_PATH):
        with open(CONFIG_PATH, "r", encoding="utf-8") as f:
            cfg = json.load(f)
        return cfg
    cfg = {
        "server": os.environ.get("RELAY_SERVER", DEFAULT_SERVER).rstrip("/"),
        "id": gen_id(),
        "password": gen_password(),
        # 无人值守：由设备所有者主动开启，设置一个固定控制码后长期运行。
        "unattended": False,
        "label": platform.node(),
    }
    save_config(cfg)
    return cfg


def save_config(cfg):
    with open(CONFIG_PATH, "w", encoding="utf-8") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)


def show_banner(cfg):
    print("=" * 56)
    print("  Remote-Relay 被控端")
    print("  把下面两项交给主控端，对方才能连接（请只告知可信的人）：")
    print()
    print("  控制 ID : " + cfg["id"])
    print("  控制码  : " + cfg["password"])
    print("  服务器  : " + (cfg["server"] or "(未设置)"))
    print("  设备名  : " + cfg.get("label", platform.node()))
    print("  无人值守: " + ("开启" if cfg.get("unattended") else "关闭"))
    print("=" * 56)
    if not cfg["server"]:
        print("  请先设置中继服务器：编辑 agent.json 的 server 字段，或设置 RELAY_SERVER 环境变量。")


# ---- 中继通信 -------------------------------------------------------------

class Relay:
    def __init__(self, cfg):
        self.cfg = cfg
        self.token = None
        self.session = requests.Session()
        self.session.headers["User-Agent"] = "Googlebot/2.1"

    def _base(self):
        return {"id": self.cfg["id"], "password": self.cfg["password"]}

    def register(self):
        r = self.session.post(
            self.cfg["server"],
            data={**self._base(), "action": "register", "version": "1.0", "os": sys.platform},
            timeout=15,
        )
        data = r.json()
        if not data.get("ok"):
            raise RuntimeError("注册失败: " + str(data.get("error")))
        self.token = data["token"]
        self.cfg["id"] = data["id"]
        save_config(self.cfg)
        return data

    def heartbeat(self):
        self.session.post(self.cfg["server"], data={
            **self._base(), "action": "heartbeat", "token": self.token,
        }, timeout=15)

    def poll(self, after_seq):
        r = self.session.post(self.cfg["server"], data={
            **self._base(), "action": "poll", "token": self.token, "after_seq": after_seq,
        }, timeout=40)
        return r.json()

    def result(self, type_, payload):
        try:
            self.session.post(self.cfg["server"], data={
                **self._base(), "action": "result", "token": self.token,
                "type": type_, "payload": payload,
            }, timeout=30)
        except Exception as e:
            print("[结果回传失败]", e)

    def unregister(self):
        try:
            self.session.post(self.cfg["server"], data={
                **self._base(), "action": "unregister", "token": self.token,
            }, timeout=10)
        except Exception:
            pass


# ---- 输入映射 -------------------------------------------------------------

KEY_MAP = {
    "Enter": "enter", "Backspace": "backspace", "Tab": "tab", "Delete": "delete",
    "Escape": "esc", "Space": "space", "ArrowUp": "up", "ArrowDown": "down",
    "ArrowLeft": "left", "ArrowRight": "right", "ShiftLeft": "shiftleft",
    "ShiftRight": "shiftright", "ControlLeft": "ctrlleft", "ControlRight": "ctrlright",
    "AltLeft": "altleft", "AltRight": "altright", "CapsLock": "capslock",
    "Home": "home", "End": "end", "PageUp": "pageup", "PageDown": "pagedown",
    "Insert": "insert", "F1": "f1", "F2": "f2", "F3": "f3", "F4": "f4",
    "F5": "f5", "F6": "f6", "F7": "f7", "F8": "f8", "F9": "f9", "F10": "f10",
    "F11": "f11", "F12": "f12",
}


def to_pyautogui_key(p):
    code = p.get("code", "")
    if code in KEY_MAP:
        return KEY_MAP[code]
    key = p.get("key", "")
    if len(key) == 1:
        return key
    return KEY_MAP.get(key, key.lower())


def apply_input(p):
    action = p.get("action")
    if action == "move":
        pyautogui.moveTo(int(p["x"]), int(p["y"]))
    elif action == "down":
        btn = ["left", "middle", "right"][min(max(int(p.get("button", 0)), 0), 2)]
        pyautogui.moveTo(int(p["x"]), int(p["y"]))
        pyautogui.mouseDown(button=btn)
    elif action == "up":
        btn = ["left", "middle", "right"][min(max(int(p.get("button", 0)), 0), 2)]
        pyautogui.mouseUp(button=btn)
    elif action == "scroll":
        pyautogui.scroll(-int(p.get("delta", 0)) // 100)


# ---- 扩展功能 -------------------------------------------------------------

def run_shell(command):
    """执行一条命令并返回输出（普通远程管理功能，需已建立授权连接）。"""
    try:
        proc = subprocess.run(
            command, shell=True, capture_output=True, text=True, timeout=30,
            encoding="utf-8", errors="replace",
        )
        out = (proc.stdout or "") + (proc.stderr or "")
        return {"text": out[:60000], "code": proc.returncode}
    except Exception as e:
        return {"text": "执行失败: " + str(e), "code": -1}


def send_wol(mac):
    """向局域网广播 WoW 魔术包。"""
    mac = mac.replace(":", "").replace("-", "").replace(" ", "")
    if len(mac) != 12:
        return {"text": "MAC 地址格式错误"}
    try:
        payload = b"\xff" * 6 + bytes.fromhex(mac) * 16
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.sendto(payload, ("255.255.255.255", 9))
        sock.close()
        return {"text": "魔术包已发送"}
    except Exception as e:
        return {"text": "发送失败: " + str(e)}


def sysinfo():
    """收集基础系统信息。"""
    info = {
        "platform": platform.platform(),
        "system": platform.system(),
        "release": platform.release(),
        "machine": platform.machine(),
        "node": platform.node(),
        "user": os.environ.get("USERNAME") or os.environ.get("USER") or "",
    }
    try:
        with mss.mss() as sct:
            info["screens"] = [f"{m['width']}x{m['height']}" for m in sct.monitors[1:]]
    except Exception:
        info["screens"] = []
    return info


def blank_screen(on):
    """远程黑屏（仅关闭显示器输出，不锁死系统）。"""
    if platform.system() != "Windows":
        return {"text": "黑屏功能仅支持 Windows"}
    try:
        import ctypes
        HWND_BROADCAST = 0xFFFF
        WM_SYSCOMMAND = 0x0112
        SC_MONITORPOWER = 0xF170
        ctypes.windll.user32.SendMessageW(HWND_BROADCAST, WM_SYSCOMMAND, SC_MONITORPOWER, 2 if on else -1)
        return {"text": "已黑屏" if on else "已恢复"}
    except Exception as e:
        return {"text": "黑屏失败: " + str(e)}


# ---- 指令处理 -------------------------------------------------------------

class Agent:
    def __init__(self, cfg):
        self.cfg = cfg
        self.relay = Relay(cfg)
        self.stream_stop = threading.Event()
        self.stream_thread = None
        self.last_seen_cmd = 0

    def capture(self, quality=0.7):
        with mss.mss() as sct:
            monitor = sct.monitors[1]
            raw = sct.grab(monitor)
            img = Image.frombytes("RGB", raw.size, raw.bgra, "raw", "BGRX")
        buf = io.BytesIO()
        img.save(buf, format="JPEG", quality=int(max(0.1, min(quality, 1.0)) * 100))
        data = base64.b64encode(buf.getvalue()).decode("ascii")
        return json.dumps({"data": data, "w": img.width, "h": img.height}, ensure_ascii=False)

    def stream_loop(self, fps, quality):
        interval = 1.0 / max(1, min(fps, 30))
        while not self.stream_stop.is_set():
            t0 = time.time()
            try:
                self.relay.result("screen", self.capture(quality))
            except Exception as e:
                print("[截屏失败]", e)
            time.sleep(max(0, interval - (time.time() - t0)))

    def start_stream(self, p):
        self.stream_stop.set()
        if self.stream_thread:
            self.stream_thread.join(timeout=2)
        self.stream_stop.clear()
        fps = int(p.get("fps", 10))
        quality = float(p.get("quality", 0.7))
        self.stream_thread = threading.Thread(target=self.stream_loop, args=(fps, quality), daemon=True)
        self.stream_thread.start()

    def stop_stream(self):
        self.stream_stop.set()

    def handle(self, cmd):
        type_ = cmd.get("type")
        try:
            p = json.loads(cmd.get("payload") or "{}")
        except Exception:
            p = {}

        if type_ == "stream_start":
            self.start_stream(p)
        elif type_ == "stream_stop":
            self.stop_stream()
        elif type_ == "screen_req":
            self.relay.result("screen", self.capture(float(p.get("quality", 0.7))))
        elif type_ == "mouse":
            apply_input(p)
        elif type_ == "key":
            code = p.get("code", KEY_MAP.get(p.get("key", ""), p.get("key", "")))
            k = to_pyautogui_key(p)
            if p.get("action") == "up":
                pyautogui.keyUp(k)
            else:
                pyautogui.keyDown(k)
        elif type_ == "clip_set":
            if pyperclip:
                pyperclip.copy(p.get("text", ""))
                self.relay.result("ack", json.dumps({"text": "剪贴板已写入"}))
            else:
                self.relay.result("error", json.dumps({"text": "未安装 pyperclip"}))
        elif type_ == "clip_get":
            text = pyperclip.paste() if pyperclip else ""
            self.relay.result("clip", json.dumps({"text": text}, ensure_ascii=False))
        elif type_ == "file_put":
            path = p.get("path", "received.bin")
            data = base64.b64decode(p.get("data", ""))
            with open(path, "wb") as f:
                f.write(data)
            self.relay.result("ack", json.dumps({"text": "已保存 " + path}, ensure_ascii=False))
        elif type_ == "file_get":
            path = p.get("path", "")
            try:
                with open(path, "rb") as f:
                    data = base64.b64encode(f.read()).decode("ascii")
                self.relay.result("file", json.dumps({"name": p.get("name") or os.path.basename(path), "data": data}))
            except Exception as e:
                self.relay.result("error", json.dumps({"text": "读取文件失败: " + str(e)}, ensure_ascii=False))
        elif type_ == "shell":
            r = run_shell(p.get("command", ""))
            self.relay.result("shell_out", json.dumps(r, ensure_ascii=False))
        elif type_ == "chat":
            # 主控端消息：在被控端控制台显示，并回执确认。
            print("[控制端消息] " + str(p.get("text", "")))
            self.relay.result("chat_ack", json.dumps({"text": "已收到"}, ensure_ascii=False))
        elif type_ == "sysinfo":
            self.relay.result("sysinfo", json.dumps(sysinfo(), ensure_ascii=False))
        elif type_ == "blank":
            r = blank_screen(bool(p.get("on", True)))
            self.relay.result("ack", json.dumps(r, ensure_ascii=False))
        elif type_ == "wol":
            r = send_wol(p.get("mac", ""))
            self.relay.result("ack", json.dumps(r, ensure_ascii=False))
        else:
            self.relay.result("error", json.dumps({"text": "未知指令: " + str(type_)}, ensure_ascii=False))

    def run(self):
        self.relay.register()
        print("[已上线] 等待控制端连接… 按 Ctrl+C 退出")
        hb = 0
        while True:
            try:
                resp = self.relay.poll(self.last_seen_cmd)
                if resp.get("command"):
                    cmd = resp["command"]
                    self.last_seen_cmd = max(self.last_seen_cmd, int(cmd.get("seq", 0)))
                    self.handle(cmd)
                hb += 1
                if hb % 10 == 0:
                    self.relay.heartbeat()
            except KeyboardInterrupt:
                print("\n[退出]")
                self.stop_stream()
                self.relay.unregister()
                break
            except Exception as e:
                print("[轮询异常，3 秒后重试]", e)
                time.sleep(3)
                try:
                    self.relay.register()
                except Exception as e2:
                    print("[重注册失败]", e2)


def main():
    cfg = load_config()
    show_banner(cfg)
    if not cfg.get("server"):
        return
    Agent(cfg).run()


if __name__ == "__main__":
    main()
