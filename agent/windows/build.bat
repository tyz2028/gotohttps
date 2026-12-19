@echo off
REM 在 Windows 上把被控端打包成 exe。
REM 用法：先 pip install -r requirements.txt，再双击本文件。
setlocal
cd /d "%~dp0"

echo [1/3] 安装依赖...
python -m pip install -r requirements.txt

echo [2/3] 打包 exe...
python -m PyInstaller --onefile --noconsole --name remote-relay-agent ^
  --hidden-import mss --hidden-import PIL --hidden-import pyautogui ^
  --hidden-import pyperclip --hidden-import requests agent.py

echo [3/3] 完成，输出在 dist\remote-relay-agent.exe
echo 注意：若使用 --noconsole，控制台窗口不会出现，ID/控制码将写入 agent.json。
echo       为了遵守“显式授权/可见”模型，建议去掉 --noconsole 保留控制台窗口。
pause
