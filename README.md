# meidi-nanyang

直接在局域网读取和设置美的 E3 燃气热水器的目标温度，无需 Home Assistant。已在型号 `5110170G`、子类型 `166`、美的局域网协议 v3 的实机上验证。

手机直连入口见 [Android APK 与 iPhone 方案](docs/mobile.md)。iPhone 也可以用「快捷指令」调用 MT3000 路由器代控，见 [路由器部署说明](router/README.md)。

## 使用

需要 [uv](https://docs.astral.sh/uv/) 和 Python 3.12 或以上。使用运行工具的电脑能够访问热水器所在的局域网。macOS 可在 Finder 双击 **热水器调温.command**，输入设备 IP，直接回车查温度，或输入目标温度后回车调温。

命令行示例中的 `192.0.2.10` 是占位地址，请换成自己设备的局域网 IPv4。

```bash
# 查找并核对设备身份
uv run midea-heater.py --host 192.0.2.10 discover

# 在本机预生成 40 °C 调温指令
uv run midea-heater.py --host 192.0.2.10 preview 40

# 从美居获取设备凭据，然后通过局域网读取状态
uv run midea-heater.py --host 192.0.2.10 status --meiju

# 读取原设定、设置 40 °C、重新查询并核对
uv run midea-heater.py --host 192.0.2.10 set 40 --meiju
```

`--meiju` 通过绑定设备的美居账号向美的云请求设备 Token 和 Key。工具隐藏输入，凭据仅在进程内使用。已有这台设备的 Token 和 Key 时，去掉 `--meiju` 即可在终端隐藏输入设备凭据，或由调用方提供 `MIDEA_TOKEN` 和 `MIDEA_KEY` 环境变量。该路径的状态查询和调温均通过局域网完成。

## 实现方式

工具用 [midea-local](https://github.com/midea-lan/midea-local) 发现设备、完成 v3 握手，并调用与 E3 设备匹配的查询和调温方法。查询拿到原设定后才发出调温命令，随后重新向设备查询。收到的目标值与请求值一致才确认成功。详细的通信路径、遇到的问题和其他设备的移植步骤见 [实现与验证记录](docs/implementation.md)。
