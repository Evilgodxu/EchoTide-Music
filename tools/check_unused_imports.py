# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""Kotlin 未使用导入检查：报出「导入的简单名在全文件中只出现在导入行」的那些导入。

Android lint 不检查 Kotlin 未使用导入，编译器也不告警，于是重构后的残渣会一直留着。
判定刻意取最保守的一条：只要该标识符在文件里还有第二处出现就不算未使用 —— 注释里提到、
字符串里拼出、KDoc 的 [链接] 都算出现。宁可漏报，不误删。

两处必须区别对待，否则一定误报：
- `by` 委托经 getValue / setValue 隐式调用，正文里根本不会出现这两个名字；
- 字符串模板 `${...}` 与 `$name` 内是代码，`${Build.MODEL}` 这类用法必须算使用
  （把整个字符串剥掉再做判定就会误报，故此处保留模板内的表达式）。

用法：
    python tools/check_unused_imports.py [根目录...]            仅报告（默认 app/src）
    python tools/check_unused_imports.py app/src --apply        就地删除
退出码：有待清理项为 1，否则 0（便于接进构建或本地巡检）。
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

# `by` 委托隐式调用的约定函数：正文里不出现名字，一律豁免
IMPLICIT_NAMES = {"getValue", "setValue", "provideDelegate"}

IMPORT_RE = re.compile(r"^\s*import\s+([\w.]+)(?:\s+as\s+(\w+))?\s*$")


def keep_code(text: str) -> str:
    """剥离注释与字符串内容，但保留字符串模板内的表达式。"""
    out = []
    i, n = 0, len(text)
    while i < n:
        if text.startswith('"""', i):
            i += 3
            while i < n and not text.startswith('"""', i):
                expr, i = read_template(text, i, n)
                out.append(expr)
            i += 3
            out.append(" ")
        elif text.startswith("//", i):
            end = text.find("\n", i)
            i = n if end < 0 else end
            out.append(" ")
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            i = n if end < 0 else end + 2
            out.append(" ")
        elif text[i] == '"':
            i += 1
            while i < n and text[i] != '"':
                if text[i] == "\\":
                    i += 2
                    continue
                expr, i = read_template(text, i, n)
                out.append(expr)
            i += 1
            out.append(" ")
        elif text[i] == "'":
            i += 1
            while i < n and text[i] != "'":
                i += 2 if text[i] == "\\" else 1
            i += 1
            out.append(" ")
        else:
            out.append(text[i])
            i += 1
    return "".join(out)


def read_template(text: str, i: int, n: int) -> tuple[str, int]:
    """i 处若是 `${...}` 或 `$name` 则返回其表达式与新下标，否则返回空串并前进一步。"""
    if text.startswith("${", i):
        depth, j = 1, i + 2
        while j < n and depth:
            ch = text[j]
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
            elif ch == '"':
                j += 1
                while j < n and text[j] != '"':
                    j += 2 if text[j] == "\\" else 1
            j += 1
        return " " + text[i + 2 : j - 1] + " ", j
    if text.startswith("$", i):
        matched = re.match(r"\$[A-Za-z_]\w*", text[i:])
        if matched:
            return " " + matched.group(0)[1:] + " ", i + matched.end()
    return "", i + 1


def comments_only(text: str) -> str:
    """只留注释文本：用于识别 KDoc 的 `[链接]`（它是文档引用，导入不能删）。"""
    out = []
    i, n = 0, len(text)
    while i < n:
        if text.startswith('"""', i):
            end = text.find('"""', i + 3)
            i = n if end < 0 else end + 3
        elif text.startswith("//", i):
            end = text.find("\n", i)
            out.append(text[i : n if end < 0 else end])
            i = n if end < 0 else end
        elif text.startswith("/*", i):
            end = text.find("*/", i + 2)
            out.append(text[i : n if end < 0 else end + 2])
            i = n if end < 0 else end + 2
        elif text[i] in "\"'":
            quote = text[i]
            i += 1
            while i < n and text[i] != quote:
                i += 2 if text[i] == "\\" else 1
            i += 1
        else:
            i += 1
    return "\n".join(out)


def plan_for(path: Path) -> tuple[list[str], list[str]]:
    """返回 (待删的导入行, 因 KDoc 链接而保留的导入行)。"""
    with open(path, "r", encoding="utf-8", newline="") as handle:
        text = handle.read()
    lines = text.splitlines()
    code = keep_code("\n".join(line for line in lines if not IMPORT_RE.match(line)))
    kdoc = comments_only(code)

    drop: list[str] = []
    kdoc_kept: list[str] = []
    for line in lines:
        matched = IMPORT_RE.match(line)
        if not matched:
            continue
        fq, alias = matched.group(1), matched.group(2)
        if fq.endswith(".*"):  # 通配符导入无法判定
            continue
        name = alias or fq.rsplit(".", 1)[-1]
        if name in IMPLICIT_NAMES:
            continue
        pattern = re.compile(r"(?<![\w])" + re.escape(name) + r"(?![\w])")
        if pattern.search(code):
            continue
        if re.search(r"\[" + re.escape(name) + r"[\],]", kdoc):
            kdoc_kept.append(line.strip())
            continue
        drop.append(line)
    return drop, kdoc_kept


def main() -> int:
    roots = [Path(arg) for arg in sys.argv[1:] if not arg.startswith("--")] or [Path("app/src")]
    apply = "--apply" in sys.argv

    files = dropped = 0
    for root in roots:
        for path in sorted(root.rglob("*.kt")):
            drop, kdoc_kept = plan_for(path)
            if kdoc_kept:
                print(f"[保留·KDoc 链接] {path}")
                for line in kdoc_kept:
                    print(f"    = {line}")
            if not drop:
                continue
            files += 1
            dropped += len(drop)
            print(f"[未使用] {path}")
            for line in drop:
                print(f"    - {line.strip()}")
            if not apply:
                continue
            with open(path, "r", encoding="utf-8", newline="") as handle:
                original = handle.read()
            newline = "\r\n" if "\r\n" in original else "\n"
            body = original.split(newline)
            for line in drop:  # 逐行精确匹配：同一行出现两次说明清单不可靠，就此中止
                if body.count(line) != 1:
                    print(f"中止：{path} 中目标行不唯一 -> {line.strip()}")
                    return 1
            with open(path, "w", encoding="utf-8", newline="") as handle:
                handle.write(newline.join(line for line in body if line not in drop))

    print(f"\n{'已删除' if apply else '待删除'} {dropped} 行，涉及 {files} 个文件")
    return 1 if dropped and not apply else 0


if __name__ == "__main__":
    sys.exit(main())
