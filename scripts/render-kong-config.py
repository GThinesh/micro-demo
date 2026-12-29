#!/usr/bin/env python3
"""Renders platform/kong.yaml with the live Keycloak realm RSA public key and,
when supplied, a generated partner API key.

Usage: render-kong-config.py <kong-template.yaml> <public-key.pem> [partner-api-key]
Writes the rendered Kubernetes manifest to stdout.

Without a partner API key the placeholder in the template is left untouched so
the static manifest still works for `make up` before the first `make deploy`.
"""
import re
import sys

PLACEHOLDER_KEY = "dev-partner-key-placeholder"
PARTNER_KEY_PATTERN = re.compile(r"^[A-Za-z0-9._~-]+$")


def render_public_key(template: str, public_key: str) -> str:
    pattern = re.compile(
        r"(?P<key_indent>[ ]+)rsa_public_key: \|\n(?P<block>(?:(?P=key_indent)[ ]+.*\n)+)"
    )
    match = pattern.search(template)
    if not match:
        raise SystemExit("render-kong-config: rsa_public_key block not found in template")
    block_indent = match.group("key_indent") + "  "
    rendered_block = "".join(f"{block_indent}{line}\n" for line in public_key.splitlines())
    return template[: match.start("block")] + rendered_block + template[match.end("block") :]


def render_partner_key(template: str, partner_key: str) -> str:
    if not PARTNER_KEY_PATTERN.match(partner_key):
        raise SystemExit("render-kong-config: partner API key contains invalid characters")
    if PLACEHOLDER_KEY not in template:
        raise SystemExit("render-kong-config: partner API key placeholder not found in template")
    return template.replace(PLACEHOLDER_KEY, partner_key)


def main() -> None:
    if len(sys.argv) not in (3, 4):
        raise SystemExit(
            "usage: render-kong-config.py <kong-template.yaml> <public-key.pem> [partner-api-key]"
        )
    template_path, key_path = sys.argv[1], sys.argv[2]
    with open(template_path, encoding="utf-8") as handle:
        template = handle.read()
    with open(key_path, encoding="utf-8") as handle:
        public_key = handle.read().strip()

    rendered = render_public_key(template, public_key)
    if len(sys.argv) == 4:
        rendered = render_partner_key(rendered, sys.argv[3].strip())
    sys.stdout.write(rendered)


if __name__ == "__main__":
    main()
