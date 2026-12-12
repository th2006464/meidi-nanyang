# MT3000 局域网调温服务

适用于已验证的 GL-MT3000 OpenWrt 环境和美的 E3 5110170G（子类型 166，协议 v3）。使用路由器已有的 uhttpd、Lua 5.1、LuaSocket、bit、lua-cjson 和 OpenSSL。出厂系统如缺少组件，需要按其固件版本确认可用的软件包。

| 仓库文件 | 路由器用途 |
| --- | --- |
| `heater.lua` | 放到 `/etc/meidi-nanyang/www/cgi-bin/heater`，权限 `755` |
| `meidi-nanyang.init` | 放到 `/etc/init.d/meidi-nanyang`，权限 `755` |
| `profile.example.json` | 创建 `/etc/meidi-nanyang/profile.json` 时使用的模板，实际文件权限 `600` |
| `make-shortcuts.py` | 用本地配置生成 iPhone 快捷指令，可用 macOS 的 `shortcuts sign` 签名 |

专用目录权限为 `700`。设备配置里的 `host` 是热水器地址，`token` 和 `key` 是局域网设备凭据。`http_key` 是给快捷指令用的独立访问密钥，可用 `openssl rand -hex 32` 生成。当前脚本按 GL-MT3000 默认的 `192.168.8.0/24` 局域网配置，独立监听 `192.168.8.1:8765`。采用其他网段时，更新 init 文件里的监听地址和 Lua 脚本里的网段检查。

部署前在路由器执行只读回读，传入私有配置文件路径：

```sh
lua /etc/meidi-nanyang/www/cgi-bin/heater /etc/meidi-nanyang/profile.json
```

开启运行和开机启动：

```sh
/etc/init.d/meidi-nanyang enable
/etc/init.d/meidi-nanyang start
```

快捷指令通过 HTTP POST 调用 `/cgi-bin/heater?temperature=44` 或 `temperature=46`，并携带 `Authorization: Bearer <http_key>`。兼容之前的 38 °C 和 40 °C 快捷指令。带相同授权头的 `POST /cgi-bin/heater?verify=1` 可做只读检查。接口正文只会返回「成功」或「失败」。

```sh
python3 router/make-shortcuts.py --menu \
  --base-url http://192.168.8.1:8765/cgi-bin/heater \
  --output-dir /path/to/private-output < /path/to/private-router-profile.json
```

重启时由 OpenWrt 的 procd 拉起服务。刷机或恢复出厂前，另行备份 `/etc/init.d/meidi-nanyang` 和 `/etc/meidi-nanyang/`。
