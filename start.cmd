@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo 净课表 · 南通大学
echo 服务地址: http://127.0.0.1:8137/index.html
echo 关闭本窗口即停止服务。
start "" "http://127.0.0.1:8137/index.html"
python -m http.server 8137 --bind 127.0.0.1
