"""Set up a private ESP-IDF SDK configuration in a build copy."""
import argparse
import re
from ipaddress import IPv4Address, IPv4Network
from pathlib import Path


LAN_NETWORKS = tuple(IPv4Network(network) for network in (
    "10.0.0.0/8",
    "172.16.0.0/12",
    "192.168.0.0/16",
))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("sdkconfig", type=Path)
    parser.add_argument("--pi-url", required=True)
    parser.add_argument("--env-file", type=Path, required=True)
    parser.add_argument("--offline", action="store_true", help=argparse.SUPPRESS)
    args = parser.parse_args()
    token = next((line.split("=", 1)[1] for line in args.env_file.read_text().splitlines()
                  if line.startswith("IOT_DESIGN_TOKEN=")), "")
    if not re.fullmatch(r"[a-f0-9]{32,128}", token):
        parser.error("Expected a hex IOT_DESIGN_TOKEN")
    origin = re.fullmatch(r"http://([0-9.]+):([0-9]{1,5})", args.pi_url)
    if not origin:
        parser.error("Expected the Raspberry Pi's private IPv4 HTTP address and explicit port")
    try:
        address = IPv4Address(origin[1])
    except ValueError:
        parser.error("Invalid Raspberry Pi IPv4 address")
    if not any(address in network for network in LAN_NETWORKS) or not 1 <= int(origin[2]) <= 65535:
        parser.error("Expected a private LAN IPv4 address and a valid port")

    settings = {
        "IOT_DESIGN_PI_URL": f'"{args.pi_url}"',
        "IOT_DESIGN_PI_TOKEN": f'"{token}"',
        "IOT_DESIGN_LOCAL_ONLY": "y",
        "USE_AFE_WAKE_WORD": None,
        "USE_CUSTOM_WAKE_WORD": "y",
        "SR_MN_CN_NONE": None,
        "SR_MN_CN_MULTINET6_QUANT": "y",
        "CUSTOM_WAKE_WORD": '"ni hao da er gou"',
        "CUSTOM_WAKE_WORD_DISPLAY": '"你好大耳狗"',
        "CUSTOM_WAKE_WORD_THRESHOLD": "17",
    }
    content = args.sdkconfig.read_text(encoding="utf-8").splitlines()
    prefixes = tuple(prefix for key in settings for prefix in (f"CONFIG_{key}=", f"# CONFIG_{key} is not set"))
    content = [line for line in content if not line.startswith(prefixes)]
    content.extend(f"CONFIG_{key}={value}" if value is not None else f"# CONFIG_{key} is not set"
                   for key, value in settings.items())
    args.sdkconfig.chmod(0o600)
    args.sdkconfig.write_text("\n".join(content) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
