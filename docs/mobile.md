# 手机直连热水器

两种方案都让手机在家里的 Wi-Fi 上直接与热水器通信。首次配置需要这台设备的局域网 Token 和 Key。之后在同一个局域网内可以读取水温和调温。

## 方案一 · Android APK

[下载 APK、SHA-256 和实机界面截图](https://github.com/th2006464/meidi-nanyang/releases)

支持 Android 9 及以上，已适配美的 E3 燃气热水器 `5110170G`、子类型 `166`、v3。顶部区分设备上报水温和设定温度，中间两个按钮快捷调温，底部两行修改对应预设。初始值是 38 °C 和 40 °C。保存预设只改变按钮，点击按钮才向热水器发送调温指令。

1. 安装 APK，手机连到热水器所在的 Wi-Fi。
2. 打开「连接设备」，输入设备的 IPv4、Token 和 Key，或选择「导入配置」。也可以打开「美居登录获取 Token」，输入绑定热水器的美居账号和密码。应用获取并验证凭据后会填入表单，点「保存并连接」即可。
3. 可用「自动查找热水器」填入同网段设备 IP。Token 和 Key 由已绑定设备的美居账号授权取得，局域网发现只返回设备信息。
4. 保存后先读取并显示设备状态。点击任一预设按钮后，应用重新查询设备，核对新设定温度。

成功读取设备后，在「设备设置 → 导出设备配置」保存 JSON，供另一台手机导入。配置文件包含设备凭据。

设备凭据在 App 内由 Android Keystore 管理的密钥加密。应用在前台定时查询，后台停止定时查询。查询失败时在前台自动重试，并注明设定值是否来自上次读取。设备未加热时，传感器值单独显示为待机读数。调温指令不会在连接中断后自动重发。项目用系统字体、分组卡片、清晰的状态反馈和可辨识的触控区域，参考 [Apple Design Skill](https://github.com/dickwu/apple-design-skill) 的布局与可访问性原则。

### 一次性取得手机配置

已有设备 Token 和 Key 可直接填入手机。需要通过美居重新取得时，可以在能访问热水器的电脑上运行一次下面的命令。把示例 IP 换成设备地址。命令会验证设备应答再生成文件。

```bash
uv run midea-heater.py --host 192.0.2.10 provision --meiju \
  --output heater.heater-profile.json
```

将文件通过自己控制的方式传到手机并导入。它包含设备凭据，导入成功后可以删除手机和电脑上的导出副本。电脑只参与首次配置，无需作为服务器运行。

### 构建 APK

使用 JDK、Android SDK Platform 35 和 Android Build Tools 35.0.0。设置 `ANDROID_SDK_ROOT` 后运行 `android/scripts/build-apk.sh`。产物位于 `android/build/meidi-nanyang-android.apk`，供侧载测试。

运行 `android/scripts/build-apk.sh release` 构建正式签名 APK。构建脚本从 `MEIDI_RELEASE_SIGNING_DIR` 读取签名文件和密码文件，校验正式证书指纹。试用版 v0.1.0 使用测试证书，升级到正式版时需先卸载试用版，再重新配置设备和预设。

## 方案二 · iPhone 原生 App 与快捷指令

用 SwiftUI 做同样的单屏界面，在机内用 Network.framework 完成美的局域网 UDP 单播发现和 TCP v3 会话。首次录入设备地址和凭据，并允许 iOS 的「本地网络」权限。凭据放在 iPhone 钥匙串，地址可手动录入来避免依赖 UDP 广播。

通过 App Intents 提供「读取水温」「设为预设一」「设为预设二」，让系统快捷指令、Siri 或主屏幕图标直接调用手机内的 App。无需开启 Mac，也无需在路由器或其他主机部署服务。iPhone 端需要开发和签名后通过 Xcode、TestFlight 或 App Store 安装。本次交付 Android APK，iPhone 端为实现方案。

[Apple 本地网络权限说明](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy) · [App Intents](https://developer.apple.com/documentation/appintents) · [Apple 快捷指令](https://support.apple.com/guide/shortcuts/welcome/ios)

## 协议参考

Android 端根据 [midea-local](https://github.com/midea-lan/midea-local) 的局域网封包和 E3 命令实现核对。上游许可证见 [midea-local MIT License](https://github.com/midea-lan/midea-local/blob/main/LICENSE)。
