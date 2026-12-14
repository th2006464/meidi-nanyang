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

## 巴法云与小爱同学调温

小爱同学通过巴法云打开虚拟开关。MT3000 主动通过 TLS 连接 `bemfa.com:9503`，收到对应主题上的 `on` 或 `{"on":true}` 后，向局域网调温接口发送带鉴权的 HTTP POST。接口回读热水器的目标温度，监听器根据响应记录成功或失败。关闭消息和保留消息会被忽略。调温接口只在局域网使用。

| 巴法 MQTT 主题 | 巴法设备昵称 | 小爱语音指令 |
| --- | --- | --- |
| `heater43006` | 热水器43度 | 小爱同学，打开热水器四十三度 |
| `heater44006` | 热水器44度 | 小爱同学，打开热水器四十四度 |
| `heater46006` | 热水器46度 | 小爱同学，打开热水器四十六度 |

在巴法 MQTT 控制台创建上表的主题并设置昵称。`006` 后缀用于识别开关。然后在米家「我的 → 其他平台设备 → 添加 → 巴法」授权并同步。语音使用设备昵称。设备卡片可能不会出现在米家首页。若米家自动化的「就执行」列表能选到虚拟开关，也可把无线开关的按键动作绑定到对应的「打开」操作。

### 部署到已能调温的 MT3000

在路由器安装支持 TLS 的 MQTT 客户端：

```sh
opkg update
opkg install mosquitto-client-ssl
```

从仓库根目录运行以下命令，将脚本安装到路由器：

```sh
ssh root@192.168.8.1 'umask 077; mkdir -p /etc/meidi-nanyang/bemfa'
scp -O router/heater.lua root@192.168.8.1:/etc/meidi-nanyang/www/cgi-bin/heater
scp -O router/bemfa-listener.sh root@192.168.8.1:/etc/meidi-nanyang/bemfa-listener
scp -O router/meidi-bemfa.init root@192.168.8.1:/etc/init.d/meidi-bemfa
ssh root@192.168.8.1 'chmod 700 /etc/meidi-nanyang/bemfa-listener; chmod 755 /etc/meidi-nanyang/www/cgi-bin/heater /etc/init.d/meidi-bemfa'
```

在 Mac 的 zsh 终端运行以下命令，按提示粘贴巴法 MQTT 私钥 UID。Mosquitto 将它用作客户端 ID。实际配置和热水器凭据均存放在路由器的私有文件中。

```zsh
read -rs 'bemfa_uid?粘贴巴法 MQTT 私钥 UID：'
if [[ -n "$bemfa_uid" ]]; then
  printf '%s\n' "-i $bemfa_uid" | ssh root@192.168.8.1 \
    'umask 077; cat > /etc/meidi-nanyang/bemfa/mosquitto_sub; chmod 600 /etc/meidi-nanyang/bemfa/mosquitto_sub'
fi
unset bemfa_uid
```

在路由器执行以下命令。第一条只模拟收到的 MQTT 消息，会输出三档温度，不发送调温请求。启动后可以在巴法控制台确认三个主题的订阅者在线。

```sh
printf '%s\n' 'heater43006 on' 'heater44006 on' 'heater46006 on' |
  /etc/meidi-nanyang/bemfa-listener --observe --stdin

/etc/init.d/meidi-bemfa enable
/etc/init.d/meidi-bemfa restart
logread -e meidi-bemfa
```

监听脚本实际发送的局域网请求如下。把 `HEATER_HTTP_KEY` 替换为路由器配置里的 `http_key`。如需只读验证，把查询参数替换成 `verify=1`。

```sh
curl -fsS --max-time 14 -X POST \
  -H 'Authorization: Bearer HEATER_HTTP_KEY' \
  'http://192.168.8.1:8765/cgi-bin/heater?temperature=43'
```

备份或迁移时，同时保留 `/etc/init.d/meidi-bemfa` 和 `/etc/meidi-nanyang/`。部署到其他网段时，还需更新监听脚本中的调温接口地址。
