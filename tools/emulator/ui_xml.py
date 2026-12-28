#!/usr/bin/env python3
"""Parse `uiautomator dump` XML for the Volumen emulator harness.

Only the Python standard library is used. `ui.sh` calls this helper for:

  * find / target: locate a node by visible text, content-desc, resource-id or hint
  * summary / labels: print what the current screen exposes to uiautomator
  * validate: fail early when the dumped XML is truncated or malformed

Compose notes:
  * `Text(...)` normally appears in the `text` attribute.
  * `Modifier.semantics { contentDescription = ... }` and icon
    `contentDescription` appear in `content-desc`.
  * `Modifier.testTag(...)` is NOT exported to uiautomator unless the app sets
    `testTagsAsResourceId = true`; Volumen does not, so `resource-id` is usually
    empty for Compose nodes.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
import xml.etree.ElementTree as ET
from typing import Any, Iterable

BOUNDS_RE = re.compile(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]")


def clean(value: str | None) -> str:
    """Make a value safe for one-line terminal output and TSV transport."""
    return (value or "").replace("\t", " ").replace("\r", " ").replace("\n", " ")


def parse_nodes(path: str) -> list[dict[str, Any]]:
    root = ET.parse(path).getroot()
    nodes: list[dict[str, Any]] = []
    index = 0

    def walk(element: ET.Element, ancestors: list[dict[str, Any]]) -> None:
        nonlocal index
        for child in element:
            if child.tag != "node":
                continue
            node = make_node(child, index, ancestors)
            nodes.append(node)
            index += 1
            walk(child, ancestors + [node])

    walk(root, [])
    return nodes


def make_node(
    element: ET.Element,
    index: int,
    ancestors: list[dict[str, Any]],
) -> dict[str, Any]:
    match = BOUNDS_RE.match(element.get("bounds", "") or "")
    if match:
        x1, y1, x2, y2 = (int(value) for value in match.groups())
    else:
        x1 = y1 = x2 = y2 = 0
    width = x2 - x1
    height = y2 - y1
    clickable = element.get("clickable") == "true"
    long_clickable = element.get("long-clickable") == "true"
    enabled = element.get("enabled") == "true"
    ancestor_clickable = any(
        parent["clickable"] or parent["long_clickable"] for parent in ancestors
    )
    ancestor_enabled = all(parent["enabled"] for parent in ancestors)
    return {
        "index": index,
        "depth": len(ancestors),
        "text": clean(element.get("text")),
        "desc": clean(element.get("content-desc")),
        "id": clean(element.get("resource-id")),
        "hint": clean(element.get("hint")),
        "class": clean(element.get("class")),
        "package": clean(element.get("package")),
        "bounds": clean(element.get("bounds")),
        "x1": x1,
        "y1": y1,
        "x2": x2,
        "y2": y2,
        "width": width,
        "height": height,
        "center_x": (x1 + x2) // 2,
        "center_y": (y1 + y2) // 2,
        "valid": width > 0 and height > 0,
        "clickable": clickable,
        "long_clickable": long_clickable,
        "enabled": enabled,
        "focusable": element.get("focusable") == "true",
        "focused": element.get("focused") == "true",
        "scrollable": element.get("scrollable") == "true",
        "selected": element.get("selected") == "true",
        "checked": element.get("checked") == "true",
        # Compose puts clickable/enabled on a parent node while the visible
        # Text child reports clickable=false / enabled=true.  The effective
        # values let `--clickable` and `--enabled` match what a user sees.
        "effective_clickable": clickable or long_clickable or ancestor_clickable,
        "effective_enabled": enabled and ancestor_enabled,
        "parent_clickable": ancestor_clickable and not (clickable or long_clickable),
        "disabled_by_parent": enabled and not ancestor_enabled,
    }


def selected_fields(args: argparse.Namespace) -> list[str]:
    if args.desc:
        return ["desc"]
    if args.text:
        return ["text"]
    if args.id:
        return ["id"]
    if args.all_fields:
        return ["text", "desc", "id", "hint"]
    return ["text", "desc"]


def matches(node: dict[str, Any], query: str, args: argparse.Namespace) -> bool:
    flags = re.IGNORECASE if args.ignore_case else 0
    for field in selected_fields(args):
        value = node[field]
        if not value:
            continue
        if args.regex:
            if re.search(query, value, flags):
                return True
        elif args.contains:
            if args.ignore_case:
                if query.lower() in value.lower():
                    return True
            elif query in value:
                return True
        elif args.ignore_case:
            if value.lower() == query.lower():
                return True
        elif value == query:
            return True
    return False


def filter_nodes(
    nodes: Iterable[dict[str, Any]],
    query: str,
    args: argparse.Namespace,
    *,
    include_empty: bool,
) -> list[dict[str, Any]]:
    result: list[dict[str, Any]] = []
    for node in nodes:
        if not include_empty and not node["valid"]:
            continue
        if args.clickable and not node["effective_clickable"]:
            continue
        if args.enabled and not node["effective_enabled"]:
            continue
        if matches(node, query, args):
            result.append(node)
    return result


def format_node(node: dict[str, Any]) -> str:
    parts = [f"text={node['text']!r}", f"desc={node['desc']!r}"]
    if node["id"]:
        parts.append(f"id={node['id']!r}")
    if node["hint"]:
        parts.append(f"hint={node['hint']!r}")
    parts.append(f"class={node['class']}")
    parts.append(f"bounds={node['bounds']}")
    parts.append(f"center=({node['center_x']},{node['center_y']})")
    flags: list[str] = []
    if node["effective_clickable"]:
        flags.append("clickable")
    if node["long_clickable"]:
        flags.append("long-clickable")
    if not node["effective_enabled"]:
        flags.append("disabled")
    if node["parent_clickable"]:
        flags.append("via-parent")
    if node["disabled_by_parent"]:
        flags.append("disabled-by-parent")
    if node["selected"]:
        flags.append("selected")
    if node["checked"]:
        flags.append("checked")
    if node["focused"]:
        flags.append("focused")
    if node["scrollable"]:
        flags.append("scrollable")
    if flags:
        parts.append("[" + ",".join(flags) + "]")
    return " ".join(parts)


def add_match_options(parser: argparse.ArgumentParser) -> None:
    parser.add_argument("--desc", action="store_true", help="仅匹配 content-desc")
    parser.add_argument("--text", action="store_true", help="仅匹配 text")
    parser.add_argument("--id", action="store_true", help="仅匹配 resource-id")
    parser.add_argument(
        "--all-fields",
        action="store_true",
        help="匹配 text / content-desc / resource-id / hint",
    )
    parser.add_argument("--contains", action="store_true", help="子串匹配而不是完全相等")
    parser.add_argument("--regex", action="store_true", help="把查询当作 Python 正则")
    parser.add_argument("--ignore-case", action="store_true", help="忽略大小写")
    parser.add_argument("--clickable", action="store_true", help="只保留 clickable/long-clickable 节点")
    parser.add_argument("--enabled", action="store_true", help="只保留 enabled 节点")
    parser.add_argument(
        "--include-empty",
        action="store_true",
        help="包含 bounds 为空/零尺寸的节点（通常不可点击）",
    )
    parser.add_argument("--nth", type=int, default=None, help="选择第 N 个匹配（从 1 开始）")


def choose(matches_: list[dict[str, Any]], nth: int | None) -> dict[str, Any] | None:
    if not matches_:
        return None
    if nth is None:
        return matches_[0]
    if nth < 1 or nth > len(matches_):
        return None
    return matches_[nth - 1]


def cmd_find(args: argparse.Namespace) -> int:
    nodes = parse_nodes(args.file)
    found = filter_nodes(nodes, args.query, args, include_empty=args.include_empty)
    if args.nth is not None:
        chosen = choose(found, args.nth)
        found = [chosen] if chosen is not None else []
    if not found:
        print(f"未找到匹配节点: {args.query!r}（共 {len(nodes)} 个节点）", file=sys.stderr)
        return 1
    if args.json:
        print(json.dumps(found, ensure_ascii=False, indent=2))
        return 0
    print(f"匹配 {len(found)} 个节点（query={args.query!r}）:")
    for number, node in enumerate(found, start=1):
        print(f"{number:>2}. {format_node(node)}")
    return 0


def cmd_target(args: argparse.Namespace) -> int:
    nodes = parse_nodes(args.file)
    found = filter_nodes(nodes, args.query, args, include_empty=args.include_empty)
    chosen = choose(found, args.nth)
    if chosen is None:
        if found and args.nth is not None:
            print(f"--nth {args.nth} 超出范围（共 {len(found)} 个匹配）", file=sys.stderr)
        return 1
    if not chosen["valid"]:
        print(f"匹配节点 bounds 无效: {chosen['bounds']}", file=sys.stderr)
        return 1
    # x, y and a one-line description are tab separated for `IFS=$'\t' read`.
    print(f"{chosen['center_x']}\t{chosen['center_y']}\t{format_node(chosen)}")
    return 0


def cmd_summary(args: argparse.Namespace) -> int:
    nodes = parse_nodes(args.file)
    selected: list[dict[str, Any]] = []
    for node in nodes:
        if not node["valid"]:
            continue
        clickable = node["effective_clickable"]
        has_label = bool(node["text"] or node["desc"])
        if args.clickable:
            if not clickable:
                continue
        elif args.unlabeled:
            if not clickable or has_label:
                continue
        elif not args.all:
            if not has_label:
                continue
        selected.append(node)
    total = len(selected)
    if args.limit is not None and len(selected) > args.limit:
        selected = selected[: args.limit]
    if args.json:
        print(json.dumps(selected, ensure_ascii=False, indent=2))
        return 0
    mode = "clickable" if args.clickable else "unlabeled" if args.unlabeled else "all" if args.all else "labeled"
    print(f"共 {total} 个节点，显示 {len(selected)} 个（{mode}，文件: {args.file}）")
    for node in selected:
        print(format_node(node))
    return 0


def cmd_labels(args: argparse.Namespace) -> int:
    nodes = parse_nodes(args.file)
    shown = 0
    for node in nodes:
        if not node["valid"]:
            continue
        if not node["text"] and not node["desc"]:
            continue
        bits: list[str] = []
        if node["text"]:
            bits.append(f"text={node['text'][:120]}")
        if node["desc"]:
            bits.append(f"desc={node['desc'][:120]}")
        print(f"({node['center_x']},{node['center_y']}) " + " | ".join(bits))
        shown += 1
        if args.limit is not None and shown >= args.limit:
            break
    return 0


def cmd_validate(args: argparse.Namespace) -> int:
    try:
        nodes = parse_nodes(args.file)
    except (ET.ParseError, OSError) as error:
        print(f"XML 无效: {error}", file=sys.stderr)
        return 1
    valid = sum(1 for node in nodes if node["valid"])
    print(f"OK nodes={len(nodes)} clickable_bounds={valid}")
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="ui_xml.py", description=__doc__)
    subparsers = parser.add_subparsers(dest="command", required=True)

    find = subparsers.add_parser("find", help="查找节点")
    find.add_argument("file")
    find.add_argument("query")
    add_match_options(find)
    find.add_argument("--json", action="store_true")
    find.set_defaults(func=cmd_find)

    target = subparsers.add_parser("target", help="返回第一个匹配节点的点击坐标")
    target.add_argument("file")
    target.add_argument("query")
    add_match_options(target)
    target.set_defaults(func=cmd_target)

    summary = subparsers.add_parser("summary", help="列出当前可见 UI 节点")
    summary.add_argument("file")
    summary.add_argument("--clickable", action="store_true")
    summary.add_argument("--unlabeled", action="store_true")
    summary.add_argument("--all", action="store_true")
    summary.add_argument("--limit", type=int, default=None)
    summary.add_argument("--json", action="store_true")
    summary.set_defaults(func=cmd_summary)

    labels = subparsers.add_parser("labels", help="只列出文本/描述，用于失败提示")
    labels.add_argument("file")
    labels.add_argument("--limit", type=int, default=40)
    labels.set_defaults(func=cmd_labels)

    validate = subparsers.add_parser("validate", help="校验 XML 是否完整")
    validate.add_argument("file")
    validate.set_defaults(func=cmd_validate)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        return int(args.func(args))
    except ET.ParseError as error:
        print(f"XML 解析失败: {error}", file=sys.stderr)
        return 1
    except OSError as error:
        print(f"无法读取文件: {error}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
