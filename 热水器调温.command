#!/bin/zsh

tool_dir=${0:A:h}
uv_bin=$(command -v uv)
if [[ -z "$uv_bin" ]]; then
    uv_bin="$HOME/.local/bin/uv"
fi

if [[ ! -x "$uv_bin" ]]; then
    print -u2 "找不到 uv，无法启动热水器调温工具。"
    read -r "?按回车退出。"
    exit 1
fi

read -r "device_ip?输入热水器的局域网 IPv4 地址：" || exit 1
read -r "temperature?输入目标温度（整数 °C），直接回车查看当前设定：" || exit 1
if [[ -z "$temperature" ]]; then
    "$uv_bin" run "$tool_dir/midea-heater.py" --host "$device_ip" status --meiju
else
    "$uv_bin" run "$tool_dir/midea-heater.py" --host "$device_ip" set --meiju -- "$temperature"
fi
result=$?

print
read -r "?按回车退出。"
exit "$result"
