"""Generate private Shortcuts workflows from a router profile supplied on stdin."""

import argparse
import json
import os
from pathlib import Path
import plistlib
import sys
from uuid import uuid4


def token_string(text, attachments=None):
    return {
        "WFSerializationType": "WFTextTokenString",
        "Value": {"string": text, "attachmentsByRange": attachments or {}},
    }


def action(name, **params):
    return {
        "WFWorkflowActionIdentifier": f"is.workflow.actions.{name}",
        "WFWorkflowActionParameters": params,
    }


def workflow(url, key):
    response = str(uuid4()).upper()
    header = {
        "WFSerializationType": "WFDictionaryFieldValue",
        "Value": {
            "WFDictionaryFieldValueItems": [
                {"WFItemType": 0, "WFKey": token_string("Authorization"),
                 "WFValue": token_string("Bearer " + key)}
            ],
        },
    }
    response_text = token_string("\ufffc", {
        "{0, 1}": {"Type": "ActionOutput", "OutputUUID": response, "OutputName": "Contents of URL"}
    })
    return {
        "WFWorkflowClientVersion": "3036.0.4",
        "WFWorkflowMinimumClientVersion": 411,
        "WFWorkflowMinimumClientVersionString": "411",
        "WFWorkflowIcon": {
            "WFWorkflowIconGlyphNumber": 59511,
            "WFWorkflowIconStartColor": 463140863,
        },
        "WFWorkflowTypes": [],
        "WFWorkflowInputContentItemClasses": [],
        "WFWorkflowActions": [
            action("downloadurl", WFURL=token_string(url), WFHTTPMethod="POST",
                   WFHTTPHeaders=header, ShowHeaders=True, UUID=response),
            action("showresult", Text=response_text),
        ],
    }


def preset_menu(base_url, key):
    group = str(uuid4()).upper()
    choices = ("44 °C", "46 °C")
    result = workflow(base_url, key)
    steps = [action("choosefrommenu", GroupingIdentifier=group, WFControlFlowMode=0,
                    WFMenuPrompt=token_string("选择目标温度"), WFMenuItems=list(choices))]
    for degrees, choice in zip((44, 46), choices):
        steps.append(action("choosefrommenu", GroupingIdentifier=group, WFControlFlowMode=1,
                            WFMenuItemTitle=choice))
        steps.extend(workflow(f"{base_url}?temperature={degrees}", key)["WFWorkflowActions"])
    steps.append(action("choosefrommenu", GroupingIdentifier=group, WFControlFlowMode=2))
    result["WFWorkflowActions"] = steps
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--verify", action="store_true", help="Generate a read-only test workflow.")
    parser.add_argument("--menu", action="store_true", help="Generate one shortcut with 44 °C and 46 °C choices.")
    args = parser.parse_args()
    key = json.load(sys.stdin)["http_key"]
    if not isinstance(key, str) or len(key) != 64:
        parser.error("Expected a 64-character router access key.")
    targets = [("热水器连接检查", "verify=1")] if args.verify else [
        (f"热水器 {degrees}°C", f"temperature={degrees}") for degrees in (38, 40)
    ]
    if args.menu:
        targets = [("热水器调温", None)]
    for name, query in targets:
        path = args.output_dir / f"{name}.unsigned.shortcut"
        descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(descriptor, "wb") as file:
            contents = preset_menu(args.base_url, key) if args.menu else workflow(f"{args.base_url}?{query}", key)
            plistlib.dump(contents, file, fmt=plistlib.FMT_BINARY)


if __name__ == "__main__":
    main()
