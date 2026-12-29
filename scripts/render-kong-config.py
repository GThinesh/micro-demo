#!/usr/bin/env python3
"""Renders platform/kong.yaml with the live Keycloak realm RSA public key.

Usage: render-kong-config.py <kong-template.yaml> <public-key.pem>
Writes the rendered Kubernetes manifest to stdout.
"""
import re
import sys


def main() -> None:
    if len(sys.argv) != 3:
        raise SystemExit("usage: render-kong-config.py <kong-template.yaml> <public-key.pem>")
    template_path, key_path = sys.argv[1], sys.argv[2]
    with open(template_path, encoding="utf-8") as handle:
        template = handle.read()
    with open(key_path, encoding="utf-8") as handle:
        public_key = handle.read().strip()

    pattern = re.compile(
        r"(?P<key_indent>[ ]+)rsa_public_key: \|\n(?P<block>(?:(?P=key_indent)[ ]+.*\n)+)"
    )
    match = pattern.search(template)
    if not match:
        raise SystemExit("render-kong-config: rsa_public_key block not found in template")

    block_indent = match.group("key_indent") + "  "
    rendered_block = "".join(f"{block_indent}{line}\n" for line in public_key.splitlines())
    rendered = template[: match.start("block")] + rendered_block + template[match.end("block") :]
    sys.stdout.write(rendered)


if __name__ == "__main__":
    main()
