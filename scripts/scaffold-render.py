#!/usr/bin/env python3
"""Render a Backstage golden-path skeleton with Nunjitsu-compatible values.

Supports the subset used by the Reviews golden-path skeleton:
  - ${{ values.<key> }} interpolation
  - {% raw %}...{% endraw %} blocks whose contents are copied verbatim
    (used to keep GitHub Actions ${{ github... }} expressions intact)

Only the Python standard library is required.
"""
import argparse
import os
import re
import sys
from pathlib import Path

VALUE_PATTERN = re.compile(r"\$\{\{\s*values\.([A-Za-z0-9_]+)\s*\}\}")
RAW_PATTERN = re.compile(r"\{%\s*raw\s*%\}(.*?)\{%\s*endraw\s*%\}", re.DOTALL)
RAW_TAG_PATTERN = re.compile(r"\{%\s*(?:raw|endraw)\s*%\}")


def render_text(text: str, values: dict, source: str) -> str:
    protected = []

    def protect(match: re.Match) -> str:
        protected.append(match.group(1))
        return f"\x00RAW{len(protected) - 1}\x00"

    text = RAW_PATTERN.sub(protect, text)
    if RAW_TAG_PATTERN.search(text):
        raise ValueError(f"unbalanced raw block in {source}")

    def substitute(match: re.Match) -> str:
        key = match.group(1)
        if key not in values:
            raise ValueError(f"unknown template value '{key}' in {source}")
        return str(values[key])

    text = VALUE_PATTERN.sub(substitute, text)
    if "${{ values." in text:
        raise ValueError(f"unresolved values placeholder in {source}")

    for index, raw in enumerate(protected):
        text = text.replace(f"\x00RAW{index}\x00", raw)
    return text


def render_tree(skeleton: Path, out: Path, values: dict) -> int:
    if not skeleton.is_dir():
        raise SystemExit(f"scaffold-render: skeleton directory not found: {skeleton}")
    out.mkdir(parents=True, exist_ok=True)
    count = 0
    for root, dirs, files in os.walk(skeleton):
        root_path = Path(root)
        rel_root = root_path.relative_to(skeleton)
        for name in files:
            source = root_path / name
            rel = rel_root / name
            rendered_rel = Path(render_text(str(rel).replace(os.sep, "/"), values, str(source)))
            target = out / rendered_rel
            target.parent.mkdir(parents=True, exist_ok=True)
            data = source.read_bytes()
            try:
                text = data.decode("utf-8")
            except UnicodeDecodeError:
                target.write_bytes(data)
                count += 1
                continue
            target.write_text(render_text(text, values, str(source)), encoding="utf-8", newline="")
            count += 1
    return count


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--skeleton", required=True)
    parser.add_argument("--out", required=True)
    parser.add_argument("--set", dest="sets", action="append", default=[])
    args = parser.parse_args()

    values = {}
    for item in args.sets:
        if "=" not in item:
            print(f"scaffold-render: --set expects key=value (got '{item}')", file=sys.stderr)
            return 2
        key, value = item.split("=", 1)
        values[key] = value

    try:
        count = render_tree(Path(args.skeleton), Path(args.out), values)
    except ValueError as exc:
        print(f"scaffold-render: {exc}", file=sys.stderr)
        return 1
    print(f"scaffold-render: rendered {count} files into {args.out}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
