#!/usr/bin/env python3
"""1단계(S0~S2) 정적 검증 — JDK/Gradle 없이 저장소 안에서 돌린다.

    python3 android-client/tools/verify_stage1.py

검사 항목
  1. XML 형식(res/*.xml, AndroidManifest.xml)
  2. 리소스 참조(@string/@color/@drawable/@style/@layout/@mipmap/@xml) 실재
  3. Kotlin 의 R.* 참조 실재
  4. Kotlin 패키지 = 파일 경로, 클래스 이름 = 파일 이름
  5. 프로토콜 정본 대조 — 프레임 상수·오퍼코드 값·쓰는 메시지의 와이어 필드 순서
  6. 4직업(0 기사·1 궁수·2 술사·3 사제) 고정
  7. EnterWorld 스냅샷 선도착 처리 존재
  8. 금지 항목: WebView/HTML 사용, 화면 리소스의 이전 이름(RedmoonM)
  9. Kotlin 괄호 균형(대략적 문법 검사)
"""
from __future__ import annotations

import os
import re
import sys
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)          # android-client/
REPO = os.path.dirname(ROOT)          # repository root
MAIN = os.path.join(ROOT, "app", "src", "main")
RES = os.path.join(MAIN, "res")
JAVA = os.path.join(MAIN, "java")
PROTO = os.path.join(REPO, "src", "Eldarn.Protocol")

ANDROID = "{http://schemas.android.com/apk/res/android}"
problems: list[str] = []
notes: list[str] = []


def fail(message: str) -> None:
    problems.append(message)


def rel(path: str) -> str:
    return os.path.relpath(path, ROOT)


# ---------------------------------------------------------------- 1. XML

def check_xml() -> None:
    paths = []
    for base in (RES, MAIN):
        for root, _dirs, files in os.walk(base):
            for name in files:
                if name.endswith(".xml"):
                    paths.append(os.path.join(root, name))
    for path in sorted(set(paths)):
        try:
            ET.parse(path)
        except ET.ParseError as error:
            fail(f"XML 형식 오류 {rel(path)}: {error}")
    notes.append(f"XML {len(set(paths))}개 형식 확인")


# ---------------------------------------------------------------- 2. 리소스 정의/참조

def define_resources() -> dict[str, set[str]]:
    defined: dict[str, set[str]] = {k: set() for k in ("string", "color", "style", "drawable", "layout", "mipmap", "xml")}
    for root, _dirs, files in os.walk(RES):
        folder = os.path.basename(root)
        for name in files:
            if name.endswith(".9.png"):
                defined["drawable"].add(name[:-6])
            elif name.endswith(".png") or name.endswith(".webp"):
                kind = "mipmap" if folder.startswith("mipmap") else "drawable"
                defined[kind].add(name.rsplit(".", 1)[0])
            elif name.endswith(".xml"):
                base = name[:-4]
                if folder.startswith("layout"):
                    defined["layout"].add(base)
                elif folder.startswith("mipmap"):
                    defined["mipmap"].add(base)
                elif folder.startswith("xml"):
                    defined["xml"].add(base)
                elif folder.startswith("drawable"):
                    defined["drawable"].add(base)
                elif folder.startswith("values"):
                    tree = ET.parse(os.path.join(root, name))
                    for node in tree.getroot():
                        if node.tag in ("string", "color", "style", "string-array", "integer", "bool", "dimen"):
                            name_attr = node.get("name")
                            if name_attr:
                                defined["string" if node.tag == "string-array" and False else node.tag].add(name_attr)
    return defined


REF = re.compile(r"@(?:\+)?(string|color|drawable|style|layout|mipmap|xml)/([A-Za-z0-9_.]+)")


def check_references(defined: dict[str, set[str]]) -> None:
    refs: list[tuple[str, str, str]] = []
    for base in (RES, MAIN):
        for root, _dirs, files in os.walk(base):
            for name in files:
                if not name.endswith(".xml"):
                    continue
                path = os.path.join(root, name)
                text = open(path, encoding="utf-8").read()
                for kind, target in REF.findall(text):
                    refs.append((rel(path), kind, target))
    for path, kind, target in refs:
        if target.startswith("android:"):
            continue
        if target not in defined[kind]:
            fail(f"리소스 없음 — {path}: @{kind}/{target}")
    notes.append(f"XML 리소스 참조 {len(refs)}건 확인")


# ---------------------------------------------------------------- 3~4. Kotlin

def kotlin_files() -> list[str]:
    out = []
    for root, _dirs, files in os.walk(JAVA):
        for name in files:
            if name.endswith(".kt"):
                out.append(os.path.join(root, name))
    return sorted(out)


def strip_kotlin(text: str) -> str:
    """문자열·주석을 지운 대략적 소스(괄호 균형 검사용)."""
    out = []
    i = 0
    n = len(text)
    while i < n:
        c = text[i]
        if c == '"' and text[i:i + 3] == '"""':
            end = text.find('"""', i + 3)
            i = n if end < 0 else end + 3
            continue
        if c == '"':
            i += 1
            while i < n:
                if text[i] == '\\':
                    i += 2
                    continue
                if text[i] == '"':
                    i += 1
                    break
                i += 1
            continue
        if c == "'":
            i += 1
            while i < n:
                if text[i] == '\\':
                    i += 2
                    continue
                if text[i] == "'":
                    i += 1
                    break
                i += 1
            continue
        if text[i:i + 2] == "//":
            end = text.find("\n", i)
            i = n if end < 0 else end
            continue
        if text[i:i + 2] == "/*":
            end = text.find("*/", i + 2)
            i = n if end < 0 else end + 2
            continue
        out.append(c)
        i += 1
    return "".join(out)


def check_kotlin(defined: dict[str, set[str]]) -> None:
    files = kotlin_files()
    r_refs = 0
    for path in files:
        text = open(path, encoding="utf-8").read()
        package = re.search(r"^package\s+([\w.]+)", text, re.M)
        if not package:
            fail(f"package 선언 없음 — {rel(path)}")
        else:
            expected = os.path.relpath(os.path.dirname(path), JAVA).replace(os.sep, ".")
            if package.group(1) != expected:
                fail(f"패키지-경로 불일치 — {rel(path)}: '{package.group(1)}' (기대 {expected})")

        name = os.path.basename(path)[:-3]
        class_names = re.findall(r"^(?:public |internal |private )?(?:abstract |open |sealed |data )*(?:class|object|interface|enum class)\s+(\w+)", text, re.M)
        if len(class_names) == 1 and name not in class_names:
            fail(f"파일 이름과 클래스 불일치 — {rel(path)}: {class_names}")

        for kind, target in re.findall(r"(?<!android\.)\bR\.(id|string|color|drawable|layout|mipmap|xml)\.(\w+)", text):
            r_refs += 1
            if kind not in defined:
                continue
            if target not in defined[kind]:
                fail(f"R.{kind} 없음 — {rel(path)}: R.{kind}.{target}")

        stripped = strip_kotlin(text)
        for open_c, close_c in (("{", "}"), ("(", ")"), ("[", "]")):
            if stripped.count(open_c) != stripped.count(close_c):
                fail(f"괄호 불균형 {open_c}{close_c} — {rel(path)} ({stripped.count(open_c)}/{stripped.count(close_c)})")

        for banned, why in ((r"\bWebView\b", "WebView 사용"), (r"loadUrl\(", "HTML 로드")):
            if re.search(banned, text):
                fail(f"금지 — {rel(path)}: {why}")
    notes.append(f"Kotlin {len(files)}개 · R 참조 {r_refs}건 확인")


# ---------------------------------------------------------------- 5. 프로토콜 정본 대조

def server_constants() -> dict[str, int]:
    path = os.path.join(PROTO, "ProtocolConstants.cs")
    text = open(path, encoding="utf-8").read()
    values: dict[str, int] = {}
    for name, raw in re.findall(r"public const (?:byte|int|uint|ushort)\s+(\w+)\s*=\s*([0-9x*+ /()-]+)", text):
        try:
            if re.fullmatch(r"[0-9x+* /()\t-]+", raw):
                values[name] = int(eval(raw, {"__builtins__": {}}, {}))  # 단순 산술식만
        except Exception:
            pass
    return values


def server_opcodes() -> dict[str, int]:
    path = os.path.join(PROTO, "Opcode.cs")
    text = open(path, encoding="utf-8").read()
    block = re.search(r"public enum Opcode[^{]*\{(.*?)\n\}", text, re.S)
    if not block:
        fail("Opcode.cs enum 을 읽지 못했습니다")
        return {}
    body = re.sub(r"//.*", "", block.group(1))
    out: dict[str, int] = {}
    for name, raw in re.findall(r"(\w+)\s*=\s*(\d+)", body):
        out[name] = int(raw)
    return out


def client_opcodes() -> dict[str, int]:
    path = os.path.join(JAVA, "m", "eldarn", "client", "protocol", "Protocol.kt")
    text = open(path, encoding="utf-8").read()
    block = re.search(r"object Op\s*\{(.*?)\n\}", text, re.S)
    if not block:
        fail("Protocol.kt 의 Op 를 읽지 못했습니다")
        return {}
    return {name: int(raw) for name, raw in re.findall(r"const val (\w+)\s*=\s*(\d+)", block.group(1))}


def check_protocol() -> None:
    srv = server_constants()
    path = os.path.join(JAVA, "m", "eldarn", "client", "protocol", "Protocol.kt")
    text = open(path, encoding="utf-8").read()
    block = re.search(r"object ProtocolConstants\s*\{(.*?)\n\}", text, re.S)
    if not block:
        fail("ProtocolConstants 를 읽지 못했습니다")
        return
    client = {}
    for name, raw in re.findall(r"const val (\w+)(?::\s*\w+)?\s*=\s*([0-9x*+ /()-]+)", block.group(1)):
        try:
            client[name] = int(eval(raw, {"__builtins__": {}}, {}))
        except Exception:
            pass
    pairs = [
        ("VERSION", "Version"),
        ("LENGTH_PREFIX_SIZE", "LengthPrefixSize"),
        ("HEADER_SIZE", "HeaderSize"),
        ("MAX_PAYLOAD_SIZE", "MaxPayloadSize"),
        ("MAX_STRING_LENGTH", "MaxStringLength"),
    ]
    for client_name, server_name in pairs:
        if client.get(client_name) != srv.get(server_name):
            fail(f"프레임 상수 불일치 {client_name}: 클라이언트 {client.get(client_name)} / 서버 {srv.get(server_name)}")
    notes.append(
        "프레임 상수 "
        + " ".join(f"{n}={client.get(n)}" for n, _ in pairs)
    )

    opcodes = server_opcodes()
    # 1단계에서 쓰는 MVP 추가 오퍼코드 — 이 저장소 HEAD 의 enum 에 아직 없고 정본 문서(§5)에만 있다.
    for name, value in (("MapChangeResult", 145), ("EntityEnter", 153), ("EntityLeave", 154),
                        ("PartySettings", 80), ("MailContent", 155)):
        opcodes.setdefault(name, value)
    cops = client_opcodes()
    alias = {
        "NONE": "None", "LOGIN": "Login", "CREATE_CHARACTER": "CreateCharacter", "ENTER_WORLD": "EnterWorld",
        "MOVE": "Move", "ATTACK": "Attack", "CHAT": "Chat", "PING": "Ping", "INVENTORY_LIST": "InventoryList",
        "LOGIN_RESULT": "LoginResult", "CHARACTER_LIST": "CharacterList", "ENTER_WORLD_RESULT": "EnterWorldResult",
        "WORLD_SNAPSHOT": "WorldSnapshot", "CHAT_BROADCAST": "ChatBroadcast", "ERROR_RESULT": "ErrorResult",
        "PONG": "Pong", "INVENTORY_LIST_RESULT": "InventoryListResult", "EFFECTS_UPDATE": "EffectsUpdate",
        "MAP_CHANGE_RESULT": "MapChangeResult", "ENTITY_ENTER": "EntityEnter", "ENTITY_LEAVE": "EntityLeave",
        "MAIL_READ": "MailRead", "SHOP_LIST": "ShopList", "PARTY_SETTINGS": "PartySettings",
        "MAIL_RESULT": "MailResult", "MAIL_CONTENT": "MailContent",
        # NPC 대화·상점·아이템 퀵슬롯(2026-12-10) — 정본 §4·§5·§7.11 과 1:1
        "USE_ITEM": "UseItem", "MVP_INTERACT": "MvpInteract", "MVP_SHOP_BUY": "MvpShopBuy",
        "MVP_SHOP_SELL": "MvpShopSell", "MVP_INVENTORY": "MvpInventory", "MVP_QUEST_ACCEPT": "MvpQuestAccept",
        "INVENTORY_UPDATE": "InventoryUpdate", "MVP_NPC_DIALOG": "MvpNpcDialog",
        "MVP_SHOP_LIST": "MvpShopList", "MVP_INVENTORY_RESULT": "MvpInventoryResult",
        "MVP_QUEST_UPDATE": "MvpQuestUpdate",
    }
    for client_name, server_name in alias.items():
        if client_name not in cops:
            fail(f"클라이언트 오퍼코드 누락 {client_name}")
            continue
        if server_name not in opcodes:
            fail(f"서버 enum 에 {server_name} 없음")
            continue
        if cops[client_name] != opcodes[server_name]:
            fail(f"오퍼코드 불일치 {client_name}: 클라이언트 {cops[client_name]} / 서버 {opcodes[server_name]}")
    notes.append(f"오퍼코드 {len(alias)}종 값 일치")

    # 쓰는 메시지의 와이어 필드 순서 — 정본 §5 의 본문 순서를 그대로 옮겨 적는다.
    expected = {
        "LoginResultMsg": ["bool", "uint16", "string", "string", "string", "int32", "bool"],
        "CharacterListMsg": ["uint16", "string", "int32", "summary"],
        "EnterWorldMsg": ["bool", "uint16", "string", "int32", "int64", "string", "byte",
                          "int32", "int32", "int32", "int32", "int32", "int32", "int64",
                          "int32", "int32", "int32", "int32"],
        "WorldSnapshotMsg": ["int32", "int64", "int32", "int32", "int32", "int32", "int32",
                             "int32", "int32", "int64", "int32", "int32", "int32", "int32",
                             "int32", "int32", "entities", "int32", "string"],
        "ErrorResultMsg": ["uint16", "string", "uint16"],
        "PongMsg": ["int64", "int64", "int32"],
        "ChatBroadcastMsg": ["byte", "string", "string", "int64"],
        "EntityEnterMsg": ["int32", "entities"],
        "EntityLeaveMsg": ["int32", "int32"],
        "MapChangeResultMsg": ["bool", "uint16", "string", "int32", "string", "int32", "int32"],
        "InventoryListMsg": ["uint16", "int64", "int32", "items"],
        "MailResultMsg": ["bool", "uint16", "string", "int64", "int64", "string", "int32"],
        # 첨부는 count× (string itemCode, string itemName, int32 quantity) 로 펼쳐 읽는다.
        "MailContentMsg": ["int64", "string", "string", "int64", "string", "int64", "int32",
                           "string", "string", "int32", "bool"],
        # 전투·스킬·사망 — 정본 §5 (140·141·142·119·149). 149 는 count×대상 5필드까지 펼친다.
        "CombatEventMsg": ["int32", "int32", "int32", "bool", "bool", "byte", "string", "int32"],
        "DeathNoticeMsg": ["string", "string", "int32", "int32", "int32"],
        "StatUpdateMsg": ["int32"] * 15,
        "SkillCastResultMsg": ["bool", "uint16", "string", "string", "int32", "bool", "int32", "int32", "int32"],
        "MvpEffectMsg": ["int32", "string", "int32", "int32", "int32", "int32", "int32",
                         "int32", "int32", "int32", "bool", "bool"],
        # 소지품 갱신(112) — uint16 code, string notice, int64 gold, count×InventoryItem.
        "InventoryUpdateMsg": ["uint16", "string", "int64", "int32", "items"],
        # NPC 대화(146) — int32 npcId, uint8 kind, string name, string text, count×string.
        "MvpNpcDialogMsg": ["int32", "byte", "string", "string", "int32", "string"],
        # 상점 목록(147) — 148·147 은 와이어에만 있는 codeText(문자열)를 code 뒤에 쓴다.
        "MvpShopListMsg": ["uint16", "int32", "string", "string", "int32",
                           "int32", "string", "string", "int32", "int32", "int32"],
        # MVP 소지품(148) — uint16 code, string codeText, int64 gold, count×MvpInventoryItem(8).
        "MvpInventoryResultMsg": ["uint16", "string", "int64", "int32",
                                  "int32", "int32", "string", "string", "int32", "bool", "string", "int32"],
        # MVP 퀘스트 진행(152) — int32 questId, int32 progress, int32 goal, uint8 state, string title.
        "MvpQuestUpdateMsg": ["int32", "int32", "int32", "byte", "string"],
    }
    messages = open(os.path.join(JAVA, "m", "eldarn", "client", "protocol", "Messages.kt"), encoding="utf-8").read()
    for cls, want in expected.items():
        match = re.search(rf"class {cls}\b(.*?)\n\}}", messages, re.S)
        if not match:
            fail(f"Messages.kt 에 {cls} 없음")
            continue
        body = match.group(1)
        seq: list[str] = []
        token_re = re.compile(r"r\.read(Bool|Byte|UInt16|Int32|Int64|String)\(|(\w+)\.read\(r\)")
        for t in token_re.finditer(body):
            if t.group(1):
                seq.append({"Bool": "bool", "Byte": "byte", "UInt16": "uint16", "Int32": "int32",
                            "Int64": "int64", "String": "string"}[t.group(1)])
            else:
                seq.append({"EntitySnapshotMsg": "entities", "CharacterSummary": "summary",
                            "InventoryItemMsg": "items", "MailAttachmentMsg": "attachments"}.get(
                    t.group(2), t.group(2).lower()))
        got = list(seq)
        if got != want:
            fail(f"필드 순서 불일치 {cls}: 클라이언트 {got} / 정본 {want}")
    notes.append(f"메시지 필드 순서 {len(expected)}종 대조 (정본 개정 85bf8d1 + 전투·스킬 5종)")


# ---------------------------------------------------------------- 6~8. 도메인 규칙

def check_domain() -> None:
    classes = open(os.path.join(JAVA, "m", "eldarn", "client", "game", "Classes.kt"), encoding="utf-8").read()
    for expected in ("무쇠성 기사", "숲 궁수", "유적 술사", "호수 사제"):
        if expected not in classes:
            fail(f"4직업 이름 누락: {expected}")
    ids = re.findall(r"CharacterClass\(\s*(\d+),\s*\"([^\"]+)\"", classes)
    got = {int(i): name for i, name in ids}
    if got != {0: "무쇠성 기사", 1: "숲 궁수", 2: "유적 술사", 3: "호수 사제"}:
        fail(f"직업 id 매핑이 다르다: {got}")
    notes.append("4직업 id 0~3 매핑 확인")

    client = open(os.path.join(JAVA, "m", "eldarn", "client", "net", "GameClient.kt"), encoding="utf-8").read()
    for token in ("snapshotBeforeEnterResult", "EPILOGUE" if False else "ENTER 첫 스냅샷이 EnterWorldResult보다 먼저 도착"):
        if token not in client:
            fail(f"EnterWorld 스냅샷 선도착 처리가 없다: {token}")
    if "state.resetWorld()" not in client:
        fail("EnterWorld 거절 시 상태 되돌림이 없다")
    notes.append("EnterWorld 선도착 스냅샷 처리 확인")

    for path in kotlin_files() + [os.path.join(RES, "values", "strings.xml"),
                                  os.path.join(RES, "layout", "activity_game.xml")]:
        text = open(path, encoding="utf-8").read()
        if "RedmoonM" in text:
            fail(f"이전 이름이 남아 있다 — {rel(path)}")
    notes.append("화면 리소스·코드에 RedmoonM 0건")


def main() -> int:
    if not os.path.isdir(PROTO):
        print(f"프로토콜 원본을 찾지 못했습니다: {PROTO}")
        return 2
    check_xml()
    defined = define_resources()
    check_references(defined)
    check_kotlin(defined)
    check_protocol()
    check_domain()

    print("== 1단계 정적 검증 ==")
    for note in notes:
        print("  ·", note)
    if problems:
        print(f"\n실패 {len(problems)}건")
        for problem in problems:
            print("  ✗", problem)
        return 1
    print("\nPASS — 문제 0건")
    return 0


if __name__ == "__main__":
    sys.exit(main())
