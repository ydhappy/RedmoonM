#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
프로토콜 정본 문서 검증 (docs/03-프로토콜-정본.md ↔ src/Eldarn.Protocol)
=====================================================================

목적
----
클라이언트 구현자가 믿고 쓰는 문서(`docs/03-프로토콜-정본.md`)가 코드와 어긋나지 않았는지
기계적으로 대조한다. 코드가 바뀌면 이 스크립트가 실패하므로, 문서를 같이 고치지 않으면
게이트가 막힌다.

검사 항목
---------
  C1  Opcode.cs `enum Opcode`의 값·이름 == 문서 오퍼코드 표(§4·§4.1·§5)의 코드·이름
      - 문서에 없는 코드(누락) 0건
      - enum에 없는 코드(문서만 있음) 0건
      - 같은 코드에 다른 이름(오타·개명 누락) 0건
  C2  문서 표의 `타입` 열이 `Messages*.cs`의 record 이름과 일치하고,
      그 record의 파라미터 수 == 문서의 `필드` 값
  C3  Opcode.cs `enum ErrorCode`·`enum FrameError`의 값·이름 == 문서 오류 코드 표(§6)
  C4  오퍼코드 방향 구간(1..99 클라이언트→서버, 101..199 서버→클라이언트)을 문서가 지킨다
      (Opcode.cs 상단 주석의 규약)

경고(실패 아님)
---------------
  W1  어느 오퍼코드 행에도 등장하지 않는 record (코드에만 있는 메시지) — §11 불일치 목록의 근거
  W2  `타입` 열이 `—`인데 본문이 비어 있지 않은 행 (바디 규칙을 사람이 읽고 판단해야 하는 행)
  W3  본문에 "와이어 전용" 표시가 있는 행 (record 필드 수와 와이어 필드 수가 다른 곳)

사용법
------
    python3 scripts/check_protocol_doc.py [--doc PATH] [--protocol-dir DIR] [--verbose]

    기본 doc:            <repo>/docs/03-프로토콜-정본.md
    기본 protocol-dir:   <repo>/src/Eldarn.Protocol

종료 코드: 0 = 불일치 0건, 1 = 불일치 있음, 2 = 입력 오류(파일 없음 등)
"""

from __future__ import annotations

import argparse
import glob
import os
import re
import sys

REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# --------------------------------------------------------------------------- 파싱


def read(path: str) -> str:
    with open(path, encoding="utf-8") as fh:
        return fh.read()


def enum_members(source: str, name: str) -> list[tuple[int, str]]:
    """`enum <name> ... { A = 0, B = 1 }` → [(값, 이름)] (주석·공백 제거)."""
    match = re.search(r"enum\s+" + re.escape(name) + r"\s*(?::\s*\w+\s*)?\{", source)
    if not match:
        raise ValueError(f"enum {name} not found")
    i = match.end()
    depth = 1
    j = i
    while depth > 0 and j < len(source):
        if source[j] == "{":
            depth += 1
        elif source[j] == "}":
            depth -= 1
        j += 1
    body = source[i:j - 1]
    body = re.sub(r"//[^\n]*", "", body)
    body = re.sub(r"/\*.*?\*/", "", body, flags=re.S)
    members: list[tuple[int, str]] = []
    for item in body.split(","):
        item = item.strip()
        if not item:
            continue
        if "=" not in item:
            raise ValueError(f"enum {name}: value-less member {item!r}")
        key, value = item.split("=", 1)
        members.append((int(value.strip()), key.strip()))
    return members


def record_arities(source: str) -> dict[str, int]:
    """`public sealed record Name(...)` → {이름: 파라미터 수}. 본문 없는 record는 0."""
    out: dict[str, int] = {}
    for match in re.finditer(r"public\s+(?:sealed\s+)?record\s+(\w+)\s*(\(|\{)", source):
        name = match.group(1)
        if match.group(2) == "{":
            out[name] = 0
            continue
        i = match.end()
        depth = 1
        j = i
        while depth > 0 and j < len(source):
            ch = source[j]
            if ch in "([<{":
                depth += 1
            elif ch in ")]>}":
                depth -= 1
            j += 1
        params = split_top_level(source[i:j - 1])
        out[name] = len(params)
    return out


def split_top_level(text: str) -> list[str]:
    parts: list[str] = []
    depth = 0
    cur = ""
    for ch in text:
        if ch in "([<{":
            depth += 1
        elif ch in ")]>}":
            depth -= 1
        if ch == "," and depth == 0:
            if cur.strip():
                parts.append(cur.strip())
            cur = ""
        else:
            cur += ch
    if cur.strip():
        parts.append(cur.strip())
    return parts


def strip_cell(cell: str) -> str:
    """`| `Login` |` → `Login`, `—` → `-`."""
    value = cell.strip()
    if value.startswith("`") and value.endswith("`") and len(value) >= 2:
        value = value[1:-1].strip()
    if value in ("—", "–", "-", ""):
        return "-"
    return value


def parse_doc_tables(text: str):
    """문서 표를 헤더 종류별로 나눠 행을 모은다.

    반환: (opcode_rows, enum_rows). 각 행은 dict.
    헤더 규칙
      오퍼코드 표: `| 코드 | 이름 | 타입 | 필드 | ... |`
      enum 표    : `| 구분 | 값 | 이름 | ... |`
    """
    opcode_rows: list[dict] = []
    enum_rows: list[dict] = []
    table: str | None = None
    for raw in text.splitlines():
        line = raw.strip()
        if not line.startswith("|"):
            table = None
            continue
        cells = [c for c in line.strip("|").split("|")]
        head = [c.strip() for c in cells]
        if "코드" in head and "이름" in head and "타입" in head:
            table = "opcode"
            continue
        if head and head[0] == "구분" and "값" in head and "이름" in head:
            table = "enum"
            continue
        if all(set(c) <= set("-: ") for c in head):
            continue  # 구분선
        if table == "opcode" and len(cells) >= 4:
            code_text = cells[0].strip()
            if not code_text.isdigit():
                continue
            opcode_rows.append({
                "code": int(code_text),
                "name": strip_cell(cells[1]),
                "type": strip_cell(cells[2]),
                "fields": cells[3].strip(),
                "body": cells[4].strip() if len(cells) > 4 else "",
                "line": line,
            })
        elif table == "enum" and len(cells) >= 3:
            value_text = cells[1].strip()
            if not value_text.isdigit():
                continue
            enum_rows.append({
                "group": cells[0].strip(),
                "value": int(value_text),
                "name": strip_cell(cells[2]),
                "line": line,
            })
    return opcode_rows, enum_rows


# --------------------------------------------------------------------------- 검사


def main() -> int:
    parser = argparse.ArgumentParser(description="프로토콜 정본 문서 ↔ 코드 대조")
    parser.add_argument("--doc", default=os.path.join(REPO, "docs", "03-프로토콜-정본.md"))
    parser.add_argument("--protocol-dir", default=os.path.join(REPO, "src", "Eldarn.Protocol"))
    parser.add_argument("--verbose", action="store_true")
    args = parser.parse_args()

    if not os.path.isfile(args.doc):
        print(f"[입력 오류] 문서가 없습니다: {args.doc}")
        return 2
    if not os.path.isdir(args.protocol_dir):
        print(f"[입력 오류] 프로토콜 디렉터리가 없습니다: {args.protocol_dir}")
        return 2

    opcode_src_path = os.path.join(args.protocol_dir, "Opcode.cs")
    if not os.path.isfile(opcode_src_path):
        print(f"[입력 오류] Opcode.cs가 없습니다: {opcode_src_path}")
        return 2

    opcode_src = read(opcode_src_path)
    opcodes = enum_members(opcode_src, "Opcode")
    error_codes = enum_members(opcode_src, "ErrorCode")
    frame_errors = enum_members(opcode_src, "FrameError")

    message_files = sorted(glob.glob(os.path.join(args.protocol_dir, "Messages", "*.cs")))
    messages_file = os.path.join(args.protocol_dir, "Messages.cs")
    if os.path.isfile(messages_file):
        message_files.append(messages_file)
    if not message_files:
        print("[입력 오류] Messages*.cs를 찾지 못했습니다")
        return 2

    arities: dict[str, int] = {}
    origin: dict[str, str] = {}
    for path in message_files:
        for name, count in record_arities(read(path)).items():
            arities[name] = count
            origin[name] = os.path.relpath(path, REPO)

    doc = read(args.doc)
    opcode_rows, enum_rows = parse_doc_tables(doc)

    errors: list[str] = []
    warnings: list[str] = []

    # ---------------- C1/C4: 오퍼코드
    doc_by_code: dict[int, dict] = {}
    for row in opcode_rows:
        if row["code"] in doc_by_code:
            errors.append(f"C1 중복 코드 {row['code']}: 문서에 두 번 나옵니다")
        doc_by_code[row["code"]] = row

    code_by_value = {value: name for value, name in opcodes}
    for value, name in opcodes:
        if value not in doc_by_code:
            errors.append(f"C1 누락: enum Opcode.{name}={value} 가 문서 표에 없습니다")
            continue
        if doc_by_code[value]["name"] != name:
            errors.append(
                f"C1 이름 불일치 {value}: enum={name}, 문서={doc_by_code[value]['name']}")
    for value, row in doc_by_code.items():
        if value not in code_by_value:
            errors.append(f"C1 문서에만 있음 {value}: `{row['name']}` 는 enum Opcode에 없습니다")

    for value, row in doc_by_code.items():
        # Opcode.cs 규약: 1..99 C→S, 101..199 S→C, 0 = None
        if value == 0:
            continue
        if not (1 <= value <= 99 or 101 <= value <= 199):
            errors.append(f"C4 규약 위반: {value} `{row['name']}` 는 1~99/101~199 구간 밖입니다")

    # ---------------- C2: 타입·필드 수
    referenced: set[str] = set()
    # 문서 어딘가에서든 이름이 나오면 "문서화됨"으로 본다(§3 공용 구조체·§11 불일치 목록 포함).
    mentioned: set[str] = set(re.findall(r"`([A-Za-z_][A-Za-z0-9_]*)`", doc))
    for row in opcode_rows:
        type_name = row["type"]
        field_text = row["fields"]
        if type_name == "-":
            if field_text not in ("0", "—", "-"):
                errors.append(
                    f"C2 타입 없는 행 {row['code']}: 필드 값은 0이어야 합니다 (지금 {field_text!r})")
            continue
        referenced.add(type_name)
        if type_name not in arities:
            errors.append(
                f"C2 타입 없음 {row['code']} `{row['name']}`: 기록된 타입 `{type_name}` 이 Messages*.cs에 없습니다")
            continue
        if not field_text.isdigit():
            errors.append(
                f"C2 필드 값 오류 {row['code']} `{row['name']}`: `{field_text}` 는 숫자가 아닙니다")
            continue
        if int(field_text) != arities[type_name]:
            errors.append(
                f"C2 필드 수 불일치 {row['code']} `{row['name']}`: "
                f"문서 {field_text} != 코드 {type_name}({arities[type_name]})")

    # ---------------- C3: 오류 코드
    doc_enums: dict[str, dict[int, dict]] = {"ErrorCode": {}, "FrameError": {}}
    for row in enum_rows:
        group = row["group"]
        if group not in doc_enums:
            errors.append(f"C3 알 수 없는 구분 `{group}` (ErrorCode/FrameError만 허용)")
            continue
        if row["value"] in doc_enums[group]:
            errors.append(f"C3 중복 {group} {row['value']}")
        doc_enums[group][row["value"]] = row

    for group, members in (("ErrorCode", error_codes), ("FrameError", frame_errors)):
        table = doc_enums[group]
        for value, name in members:
            if value not in table:
                errors.append(f"C3 누락 {group}.{name}={value} 가 문서 표에 없습니다")
            elif table[value]["name"] != name:
                errors.append(
                    f"C3 이름 불일치 {group} {value}: enum={name}, 문서={table[value]['name']}")
        enum_values = {value for value, _ in members}
        for value, row in table.items():
            if value not in enum_values:
                errors.append(f"C3 문서에만 있음 {group} {value}: `{row['name']}` 는 enum에 없습니다")

    # ---------------- 경고
    for name in sorted(arities):
        if name not in mentioned:
            warnings.append(f"W1 코드에만 있는 메시지: `{name}` ({origin[name]})")
    for row in opcode_rows:
        if row["type"] == "-" and "빈 바디" not in row["body"] and row["code"] not in (0, 130):
            warnings.append(
                f"W2 바디 설명 없음 {row['code']} `{row['name']}`: 타입이 없는데 본문이 '빈 바디'가 아닙니다")
        if "와이어 전용" in row["body"]:
            warnings.append(
                f"W3 와이어 전용 필드 {row['code']} `{row['name']}`: record 필드 수와 와이어 필드 수가 다릅니다")

    # ---------------- 출력
    print("프로토콜 정본 문서 검증")
    print(f"  문서          : {os.path.relpath(args.doc, REPO)}")
    print(f"  프로토콜 소스 : {os.path.relpath(args.protocol_dir, REPO)}")
    print(f"  Opcode        : {len(opcodes)}개 (문서 표 {len(opcode_rows)}행)")
    print(f"  ErrorCode     : {len(error_codes)}개 (문서 표 {len(doc_enums['ErrorCode'])}행)")
    print(f"  FrameError    : {len(frame_errors)}개 (문서 표 {len(doc_enums['FrameError'])}행)")
    print(f"  메시지 record : {len(arities)}개 / 오퍼코드 표가 참조 {len(referenced)}개 / 문서 언급 {len(mentioned & set(arities))}개")
    print()

    if args.verbose:
        print("  [문서 표 행]")
        for row in opcode_rows:
            print(f"    {row['code']:>4} {row['name']:<20} {row['type']:<24} {row['fields']}")
        print()

    if warnings:
        print(f"경고 {len(warnings)}건 (실패 아님)")
        for text in warnings:
            print(f"  WARN {text}")
        print()

    if errors:
        print(f"불일치 {len(errors)}건")
        for text in errors:
            print(f"  FAIL {text}")
        print()
        print("결과: FAIL — 문서와 코드가 어긋납니다. 문서를 고치거나 코드 변경 이력을 확인하세요.")
        return 1

    print("불일치 0건 — 문서의 오퍼코드·오류 코드·필드 수가 코드와 일치합니다.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
