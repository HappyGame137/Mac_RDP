#!/usr/bin/env python3
"""Generate Android resources for an optional local HTTPS update channel."""
import argparse
import json
import re
import shutil
import xml.etree.ElementTree as ET
from pathlib import Path
from urllib.parse import urlsplit


def host_for(origin: str) -> str:
    if not re.fullmatch(r"https://(?:\[[0-9a-fA-F:.]+\]|[a-zA-Z0-9.-]+)(?::[0-9]+)?", origin):
        raise ValueError("Update origins must be HTTPS URLs without a path, query or credentials")
    url = urlsplit(origin)
    if url.port == 0:
        raise ValueError("Update port must be nonzero")
    return url.hostname


def write_xml(root: ET.Element, path: Path):
    path.parent.mkdir(parents=True, exist_ok=True)
    ET.indent(root)
    ET.ElementTree(root).write(path, encoding="utf-8", xml_declaration=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("configuration", type=Path)
    parser.add_argument("resources", type=Path)
    options = parser.parse_args()

    try:
        config = json.loads(options.configuration.read_text(encoding="utf-8"))
    except FileNotFoundError:
        # A source checkout can build without a private update channel.
        origins = ("", "")
        hosts = []
        ca_file = None
    else:
        origins = (config["primary"], config.get("fallback", ""))
        hosts = [host_for(origins[0])]
        if origins[1]:
            hosts.append(host_for(origins[1]))
        ca_file = config.get("ca_file")

    strings = ET.Element("resources")
    for name, origin in zip(("update_server_primary", "update_server_fallback"), origins):
        ET.SubElement(strings, "string", name=name, translatable="false").text = origin

    security = ET.Element("network-security-config")
    ET.SubElement(security, "base-config", cleartextTrafficPermitted="false")
    if ca_file:
        ca_resource = options.resources / "raw/update_ca.pem"
        ca_resource.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(options.configuration.parent / ca_file, ca_resource)
        domain_config = ET.SubElement(security, "domain-config")
        for host in dict.fromkeys(hosts):
            ET.SubElement(domain_config, "domain").text = host
        anchors = ET.SubElement(domain_config, "trust-anchors")
        ET.SubElement(anchors, "certificates", src="@raw/update_ca")

    write_xml(strings, options.resources / "values/update_server.xml")
    write_xml(security, options.resources / "xml/update_network_security.xml")


if __name__ == "__main__":
    main()
