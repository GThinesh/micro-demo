#!/usr/bin/env python3
"""Converts a Keycloak JWKS document (JSON on stdin) to a PEM RSA public key."""
import base64
import json
import sys


def b64url_decode(value: str) -> bytes:
    return base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))


def der_length(length: int) -> bytes:
    if length < 0x80:
        return bytes([length])
    encoded = length.to_bytes((length.bit_length() + 7) // 8, "big")
    return bytes([0x80 | len(encoded)]) + encoded


def der_integer(value: int) -> bytes:
    raw = value.to_bytes((value.bit_length() + 7) // 8, "big")
    if raw[0] & 0x80:
        raw = b"\x00" + raw
    return b"\x02" + der_length(len(raw)) + raw


def der_sequence(content: bytes) -> bytes:
    return b"\x30" + der_length(len(content)) + content


def rsa_jwk_to_pem(jwk: dict) -> str:
    modulus = int.from_bytes(b64url_decode(jwk["n"]), "big")
    exponent = int.from_bytes(b64url_decode(jwk["e"]), "big")
    rsa_public_key = der_sequence(der_integer(modulus) + der_integer(exponent))
    algorithm = bytes.fromhex("300d06092a864886f70d0101010500")
    bit_string = b"\x03" + der_length(len(rsa_public_key) + 1) + b"\x00" + rsa_public_key
    spki = der_sequence(algorithm + bit_string)
    body = base64.encodebytes(spki).decode("ascii").strip()
    return f"-----BEGIN PUBLIC KEY-----\n{body}\n-----END PUBLIC KEY-----"


def main() -> None:
    jwks = json.load(sys.stdin)
    keys = jwks.get("keys", [])
    signing = [
        key
        for key in keys
        if key.get("kty") == "RSA"
        and key.get("use", "sig") == "sig"
        and key.get("alg", "RS256") == "RS256"
    ]
    if not signing:
        printing = [key.get("kid") for key in keys]
        raise SystemExit(f"jwks-public-key: no RS256 signing key found in JWKS (kids={printing})")
    print(rsa_jwk_to_pem(signing[0]))


if __name__ == "__main__":
    main()
