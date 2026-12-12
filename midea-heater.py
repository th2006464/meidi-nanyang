# /// script
# requires-python = ">=3.12"
# dependencies = ["midea-local==15.5.0"]
# ///
"""美的 E3 燃气热水器局域网调温原型。"""

import argparse
import asyncio
import json
import os
import re
import sys
from getpass import getpass
from ipaddress import IPv4Address
from pathlib import Path

from aiohttp import ClientError, ClientSession, ClientTimeout
from midealocal.cloud import get_midea_cloud
from midealocal.const import ProtocolVersion
from midealocal.device import NoSupportedProtocol
from midealocal.devices import device_selector
from midealocal.devices.e3.message import MessageE3Response
from midealocal.discover import discover
from midealocal.exceptions import MideaCloudError, NoDeviceRegistered, SocketException
from midealocal.message import MessageType


MODEL = "5110170G"
SUBTYPE = 166
TARGET = "target_temperature"


def credential(name, length):
    value = os.getenv(f"MIDEA_{name}") or (
        getpass(f"设备 {name}（输入隐藏）: ") if sys.stdin.isatty() else ""
    )
    if not re.fullmatch(rf"[0-9a-fA-F]{{{length}}}", value.strip()):
        raise ValueError(f"需要设备 {name}（{length} 个十六进制字符）。")
    return value.strip()


def make_device(info, token="", key=""):
    return device_selector(
        name="Midea E3",
        device_id=info["device_id"],
        device_type=info["type"],
        ip_address=info["ip_address"],
        port=info["port"],
        token=token,
        key=key,
        device_protocol=ProtocolVersion(info["protocol"]),
        model=info["model"],
        subtype=info["subtype"],
    )


async def get_meiju_credentials(device_id):
    if not sys.stdin.isatty():
        raise ValueError("请在 Mac 终端运行，以便输入美的美居账号。")
    account = getpass("美的美居账号（输入隐藏）: ").strip()
    password = getpass("美的美居密码（输入隐藏）: ")
    if not account or not password:
        raise ValueError("请输入绑定热水器的美的美居账号和密码。")

    try:
        async with ClientSession(timeout=ClientTimeout(total=15)) as session:
            cloud = get_midea_cloud("美的美居", session, account, password)
            if not await cloud.login():
                raise ValueError("美的美居登录失败。")
            pairs = await cloud.get_cloud_keys(device_id)
    except NoDeviceRegistered:
        raise ValueError("美居账号下找不到这台热水器，请用绑定设备的账号。") from None
    except (ClientError, MideaCloudError) as error:
        raise ValueError(f"美居云端请求失败（{type(error).__name__}）。") from None
    if not pairs:
        raise ValueError("美居没有返回这台设备的局域网凭据。")
    return [(pair["token"], pair["key"]) for pair in pairs.values()]


async def read_status(device, received):
    received.clear()
    query_answered = asyncio.Event()
    process_message = device.process_message

    def capture_query(message):
        status = process_message(message)
        if TARGET in status and MessageE3Response(message).message_type == MessageType.query:
            received.update(status)
            query_answered.set()
        return status

    # The library suppresses update callbacks outside its background supervisor.
    device.process_message = capture_query
    try:
        await device.refresh_status(check_protocol=True)
        await asyncio.wait_for(query_answered.wait(), timeout=3)
    except (NoSupportedProtocol, SocketException, TimeoutError):
        raise ValueError("未收到含设定温度的设备查询应答。") from None
    finally:
        device.process_message = process_message
    return received[TARGET]


def export_mobile_profile(output, host, token, key):
    # The receiving phone needs the raw device credentials. Limit local file access
    # and refuse to replace an existing export.
    try:
        descriptor = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    except OSError as error:
        raise ValueError(f"无法创建配置文件：{error.strerror}") from None
    with os.fdopen(descriptor, "w", encoding="utf-8") as file:
        json.dump({"host": host, "token": token, "key": key}, file)
        file.write("\n")
    print(f"已导出手机配置：{output}")


async def run(args):
    host = str(args.host)
    devices = await discover(ip_address=host)
    info = next((device for device in devices.values() if device["ip_address"] == host), None)
    if not info:
        raise ValueError(f"{host} 没有应答美的局域网发现请求。")
    if (info["type"], info["model"], info["subtype"], info["protocol"]) != (
        0xE3, MODEL, SUBTYPE, ProtocolVersion.V3
    ):
        raise ValueError(f"{host} 的设备身份与原型目标不匹配。")
    print(f"{host}:{info['port']} · 美的 E3 · {MODEL} · 子类型 {SUBTYPE} · v3", flush=True)
    if args.action == "discover":
        return

    device = make_device(info)
    if args.action in {"preview", "set"}:
        lower = device.get_attribute("temperature_min")
        upper = device.get_attribute("temperature_max")
        if not lower <= args.temperature <= upper:
            raise ValueError(f"温度需在库提供的 E3 范围 {lower:g}–{upper:g} °C 内。")
        if args.action == "preview":
            def inspect_command(message):
                packet = message.serialize()
                print(f"已在本机生成 {args.temperature} °C 的 E3 调温指令（{len(packet)} 字节）。")

            device.build_send = inspect_command
            device.set_attribute(TARGET, float(args.temperature))
            return

    if args.meiju:
        pairs = await get_meiju_credentials(info["device_id"])
    else:
        pairs = [(credential("TOKEN", 128), credential("KEY", 64))]
    for token, key in pairs:
        device = make_device(info, token, key)
        if await device.connect():
            break
    else:
        raise ValueError("设备连接或 v3 鉴权失败，请检查设备凭据和局域网连接。")

    received = {}
    try:
        async with asyncio.timeout(35):
            target = await read_status(device, received)
            print(f"设定温度 {target:g} °C")
            current = received.get("current_temperature")
            if current is not None:
                print(f"设备报告水温 {current:g} °C")
            if args.action == "provision":
                export_mobile_profile(args.output, host, token, key)
            elif args.action == "set":
                if target == args.temperature:
                    print(f"设备已经设为 {target:g} °C。")
                    return
                device.set_attribute(TARGET, float(args.temperature))
                actual = await read_status(device, received)
                if actual != args.temperature:
                    raise ValueError(f"设备回报 {actual:g} °C，写入结果未确认。")
                print(f"设备已回报新设定温度 {actual:g} °C")
    finally:
        await device.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", required=True, type=IPv4Address, help="热水器的局域网 IPv4 地址")
    actions = parser.add_subparsers(dest="action", required=True)
    actions.add_parser("discover", help="查找并识别热水器")
    status = actions.add_parser("status", help="鉴权后读取设备当前设定温度")
    status.add_argument("--meiju", action="store_true", help="用美的美居账号获取设备凭据")
    provision = actions.add_parser("provision", help="验证并导出一次性手机配网文件")
    provision.add_argument("--meiju", action="store_true", help="用美的美居账号获取设备凭据")
    provision.add_argument("--output", required=True, type=Path, help="新建配置文件路径")
    for name, help_text in (
        ("preview", "生成调温指令，指令留在本机"),
        ("set", "向设备写入设定温度并检查回读"),
    ):
        action = actions.add_parser(name, help=help_text)
        action.add_argument("temperature", type=int, metavar="°C", help="目标温度（整数）")
        if name == "set":
            action.add_argument("--meiju", action="store_true", help="用美的美居账号获取设备凭据")
    try:
        asyncio.run(run(parser.parse_args()))
    except (TimeoutError, EOFError):
        parser.exit(1, "操作超时或凭据输入已结束。\n")
    except ValueError as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
