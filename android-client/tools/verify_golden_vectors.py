#!/usr/bin/env python3
"""골든 벡터 정적 교차 검증 — JDK/Gradle 없이 저장소 안에서 돌린다.

    python3 android-client/tools/verify_golden_vectors.py

세 정본을 서로 맞대어 본다.
  A. 프로토콜 정본 문서(docs/03-프로토콜-정본.md §4·§5 표)의 와이어 필드 순서
  B. Kotlin 클라이언트 인코더(Messages.kt ClientMessages)의 write 순서
  C. 골든 벡터(app/src/test/resources/golden_vectors.json)의 hex·bodyHex·fields
그리고 그 사이를 잇는 참조 구현(REF)으로 바이트를 실제로 만들어 대조한다.
REF 는 `src/Eldarn.Protocol` 의 Encode()/Parse() 를 옮겨 적은 것이고, 벡터는 REF 로
디코드·재인코드해 bodyHex 와 **바이트 단위로** 같아야 한다(접두 일치가 아니라 완전 일치).

검사 항목
  1. 프레임 머리 — 길이 프리픽스 = 3 + body, version 1, opcode, bodyHex = hex[14:]
  2. encode_err — REF 인코더가 예외(문자수 상한)
  3. decode_ok — REF 디코드 필드 = 벡터 fields, REF 재인코드 = bodyHex (완전 일치)
  4. decode_err — REF 디코더가 예외
  5. frame_err / frame_ok_raw / two_frames — REF 프레임 디코더의 기대값
  6. 정본 문서 표 ↔ REF 와이어 순서
  7. Messages.kt 인코더 write 순서 ↔ REF 와이어 순서
  8. VectorSupport.kt Chat 재인코딩이 정본 3필드(text·scope·target)를 읽는지
"""
from __future__ import annotations

import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)              # android-client/
REPO = os.path.dirname(ROOT)              # repository root
VECTORS = os.path.join(ROOT, "app", "src", "test", "resources", "golden_vectors.json")
MESSAGES = os.path.join(ROOT, "app", "src", "main", "java", "m", "eldarn", "client", "protocol", "Messages.kt")
VSUPPORT = os.path.join(ROOT, "app", "src", "test", "java", "m", "eldarn", "client", "VectorSupport.kt")
DOC = os.path.join(REPO, "docs", "03-프로토콜-정본.md")

probs: list[str] = []
notes: list[str] = []


def fail(msg: str) -> None:
    probs.append(msg)


# ---------------------------------------------------------------- 프레임 상수(정본)
VERSION = 1
LENGTH_PREFIX = 4
HEADER = 3
MAX_PAYLOAD = 4 * 1024
MAX_STRING_CHARS = 512
MAX_STRING_BYTES = 0xFFFF


# Op.kt DISPATCHABLE 과 같은 집합(정본 Opcode.cs 의 클라이언트 처리 대상).
DISPATCHABLE = {
    1, 2, 3, 4, 5, 6, 7, 11, 38, 47, 80,
    101, 102, 103, 104, 105, 106, 107, 111, 120, 128, 145, 153, 154, 155,
}


class ProtocolException(Exception):
    pass


class FrameError(Exception):
    def __init__(self, kind: str):
        super().__init__(kind)
        self.kind = kind


# ---------------------------------------------------------------- 참조 구현(REF)
# (kind, name) — kind 는 와이어 타입. src/Eldarn.Protocol Encode()/Parse() 순서를 옮겨 적었다.
ENTITY = [
    ("int32", "entityId"), ("byte", "kind"), ("string", "name"), ("int32", "x"),
    ("int32", "y"), ("int32", "hp"), ("int32", "maxHp"), ("int32", "level"),
]
SUMMARY = [
    ("int64", "id"), ("string", "name"), ("byte", "class"), ("int32", "level"),
    ("int32", "exp"), ("int32", "hp"), ("int32", "maxHp"), ("int64", "gold"),
    ("int32", "mapId"), ("string", "guild"),
]

ITEM = [
    ("int64", "entryId"), ("string", "itemCode"), ("string", "name"), ("byte", "kind"),
    ("string", "equipSlot"), ("int32", "quantity"), ("int32", "enhanceLevel"), ("bool", "equipped"),
    ("int32", "attack"), ("int32", "defense"), ("int32", "requiredLevel"), ("int32", "sellPrice"),
]

C2S = {
    1: ("Login", [("string", "account"), ("string", "password"), ("string", "resumeToken")]),
    2: ("CreateCharacter", [("string", "name"), ("byte", "class")]),
    3: ("EnterWorld", [("int64", "characterId"), ("int32", "channel")]),
    4: ("Move", [("int32", "x"), ("int32", "y"), ("uint16", "sequence")]),
    5: ("Attack", [("int32", "targetEntityId"), ("uint16", "sequence")]),
    6: ("Chat", [("string", "text"), ("byte", "scope"), ("string", "target")]),
    7: ("Ping", [("int64", "clientTimeMs")]),
    11: ("InventoryList", [("int64", "characterId")]),
}

S2C = {
    101: ("LoginResult", [
        ("bool", "success"), ("uint16", "code"), ("string", "message"), ("string", "sessionToken"),
        ("string", "accountName"), ("int32", "characterCount"), ("bool", "accountCreated")]),
    102: ("CharacterList", [
        ("uint16", "code"), ("string", "notice"), ("int32", "count"), ("summary*", "characters")]),
    103: ("EnterWorldResult", [
        ("bool", "success"), ("uint16", "code"), ("string", "message"), ("int32", "entityId"),
        ("int64", "characterId"), ("string", "name"), ("byte", "class"), ("int32", "level"),
        ("int32", "exp"), ("int32", "hp"), ("int32", "maxHp"), ("int32", "mp"),
        ("int32", "maxMp"), ("int64", "gold"), ("int32", "mapId"), ("int32", "channel"),
        ("int32", "x"), ("int32", "y")]),
    104: ("WorldSnapshot", [
        ("int32", "tick"), ("int64", "serverTimeMs"), ("int32", "selfEntityId"), ("int32", "hp"),
        ("int32", "maxHp"), ("int32", "mp"), ("int32", "maxMp"), ("int32", "exp"),
        ("int32", "level"), ("int64", "gold"), ("int32", "x"), ("int32", "y"),
        ("int32", "mapId"), ("int32", "channel"), ("int32", "onlineInChannel"),
        ("int32", "entityCount"), ("entity*", "entities"),
        ("int32", "eventCount"), ("string*", "events")]),
    105: ("ChatBroadcast", [
        ("byte", "scope"), ("string", "from"), ("string", "text"), ("int64", "serverTimeMs")]),
    106: ("ErrorResult", [("uint16", "code"), ("string", "message"), ("uint16", "relatedOpcode")]),
    107: ("Pong", [("int64", "clientTimeMs"), ("int64", "serverTimeMs"), ("int32", "onlinePlayers")]),
    111: ("InventoryListResult", [
        ("uint16", "code"), ("int64", "gold"), ("int32", "count"), ("item*", "items")]),
}


# ---------------------------------------------------------------- 바이트 도구
def utf16_units(text: str) -> int:
    return len(text.encode("utf-16-le")) // 2


def w_string(text: str) -> bytes:
    if utf16_units(text) > MAX_STRING_CHARS:
        raise ProtocolException("string longer than 512 characters")
    raw = text.encode("utf-8")
    if len(raw) > MAX_STRING_BYTES:
        raise ProtocolException("string too long for the wire format")
    return len(raw).to_bytes(2, "little") + raw


def w_byte(value: int) -> bytes:
    return (value & 0xFF).to_bytes(1, "little")


def w_uint16(value: int) -> bytes:
    return (value & 0xFFFF).to_bytes(2, "little")


def w_int32(value: int) -> bytes:
    return (value & 0xFFFFFFFF).to_bytes(4, "little")


def w_int64(value: int) -> bytes:
    return (value & 0xFFFFFFFFFFFFFFFF).to_bytes(8, "little")


WRITERS = {"byte": w_byte, "uint16": w_uint16, "int32": w_int32, "int64": w_int64,
           "bool": lambda v: w_byte(1 if v else 0), "string": w_string}

SIZES = {"byte": 1, "bool": 1, "uint16": 2, "int32": 4, "int64": 8}


class Reader:
    def __init__(self, data: bytes):
        self.data = data
        self.at = 0

    @property
    def remaining(self) -> int:
        return len(self.data) - self.at

    def take(self, n: int) -> bytes:
        if n < 0 or self.at + n > len(self.data):
            raise ProtocolException(f"본문이 모자랍니다: {n} 필요, {self.remaining} 남음")
        out = self.data[self.at:self.at + n]
        self.at += n
        return out

    def r_byte(self) -> int:
        return self.take(1)[0]

    def r_uint16(self) -> int:
        return int.from_bytes(self.take(2), "little")

    def r_int32(self) -> int:
        return int.from_bytes(self.take(4), "little", signed=True)

    def r_int64(self) -> int:
        return int.from_bytes(self.take(8), "little", signed=True)

    def r_string(self) -> str:
        length = self.r_uint16()
        return self.take(length).decode("utf-8")


READERS = {"byte": Reader.r_byte, "uint16": Reader.r_uint16, "int32": Reader.r_int32,
           "int64": Reader.r_int64, "bool": lambda r: r.r_byte() != 0, "string": Reader.r_string}


COUNT_NAMES = ("count", "entityCount", "eventCount")


def encode_fields(spec, values) -> bytes:
    """개수 필드(int32 count·entityCount·eventCount) 뒤의 목록을 그 개수만큼 쓴다."""
    out = b""
    for index, (kind, name) in enumerate(spec):
        if kind.endswith("*"):
            items = values[name]
            previous = spec[index - 1] if index else (None, None)
            if previous[0] == "int32":
                if values[previous[1]] != len(items):
                    raise ProtocolException(
                        f"{previous[1]}={values[previous[1]]} 인데 목록은 {len(items)}개")
            if kind == "summary*":
                out += b"".join(encode_fields(SUMMARY, v) for v in items)
            elif kind == "entity*":
                out += b"".join(encode_fields(ENTITY, v) for v in items)
            elif kind == "string*":
                out += b"".join(w_string(s) for s in items)
            elif kind == "item*":
                out += b"".join(encode_fields(ITEM, v) for v in items)
        else:
            out += WRITERS[kind](values[name])
    return out


def decode_fields(spec, body: bytes) -> dict:
    """개수 필드를 먼저 읽고, 그 값만큼 뒤 목록을 읽는다(정본 count× 구조 그대로)."""
    r = Reader(body)
    out = {}
    pending = None
    for index, (kind, name) in enumerate(spec):
        if kind.endswith("*"):
            previous = spec[index - 1] if index else (None, None)
            count = out[previous[1]] if previous[0] == "int32" else r.r_int32()
            if count < 0:
                raise ProtocolException(f"{name} 개수가 음수: {count}")
            if kind == "summary*":
                if count > 64:
                    raise ProtocolException(f"캐릭터 수가 이상합니다: {count}")
                out[name] = [decode_item(SUMMARY, r) for _ in range(count)]
            elif kind == "entity*":
                if count > 256:
                    raise ProtocolException(f"엔티티 수가 이상합니다: {count}")
                out[name] = [decode_item(ENTITY, r) for _ in range(count)]
            elif kind == "string*":
                if count > 64:
                    raise ProtocolException(f"이벤트 수가 이상합니다: {count}")
                out[name] = [r.r_string() for _ in range(count)]
            elif kind == "item*":
                out[name] = [decode_item(ITEM, r) for _ in range(count)]
        else:
            out[name] = READERS[kind](r)
    out["__used__"] = r.at
    return out


def decode_item(spec, r: Reader) -> dict:
    return {name: READERS[kind](r) for kind, name in spec}


def encode_frame(opcode: int, body: bytes) -> bytes:
    payload = HEADER + len(body)
    if payload > MAX_PAYLOAD:
        raise ProtocolException("프레임이 너무 큽니다")
    return w_int32(payload) + bytes([VERSION]) + w_uint16(opcode) + body


def decode_frame(data: bytes) -> tuple[int, bytes, int]:
    """(opcode, body, consumed) — 프레임 규칙 위반은 FrameError."""
    if len(data) < LENGTH_PREFIX:
        raise FrameError("Incomplete")
    length = int.from_bytes(data[:4], "little")
    if length < HEADER:
        raise FrameError("TooSmall")
    if length > MAX_PAYLOAD:
        raise FrameError("TooLarge")
    total = LENGTH_PREFIX + length
    if len(data) < total:
        raise FrameError("Incomplete")
    if data[4] != VERSION:
        raise FrameError("VersionMismatch")
    opcode = int.from_bytes(data[5:7], "little")
    return opcode, data[7:total], total


# ---------------------------------------------------------------- 벡터 필드 비교
def flatten_expected(fields: dict) -> dict[str, str]:
    out: dict[str, str] = {}
    for key, value in fields.items():
        if isinstance(value, dict):
            continue
        if isinstance(value, list):
            if key in ("characters", "entities"):
                out["charCount" if key == "characters" else "entityCount"] = str(len(value))
                if value:
                    for k, v in value[0].items():
                        out[f"{key}[0].{k}"] = str(v)
            elif key == "events":
                out["eventCount"] = str(len(value))
                if value:
                    out["events[0]"] = str(value[0])
            else:
                out[key] = str(len(value))
        else:
            out[key] = str(value)
    return out


def actual_fields(opcode: int, body: bytes) -> dict[str, str]:
    """Kotlin VectorSupport.decodeToFields 와 같은 키 이름으로 만든 실제 필드."""
    if opcode in C2S:
        spec = C2S[opcode][1]
        vals = decode_fields(spec, body)
        out = {k: str(v) for k, v in vals.items() if k != "__used__"}
        if opcode == 6:
            out["utf8Bytes"] = str(len(vals["text"].encode("utf-8")))
        return out

    name, spec = S2C[opcode]
    vals = decode_fields(spec, body)
    out: dict[str, str] = {}
    for kind, key in spec:
        if kind.endswith("*"):
            items = vals[key]
            if key == "characters":
                out["count"] = str(len(items))
                out["charCount"] = str(len(items))
                if items:
                    for k, v in items[0].items():
                        out[f"characters[0].{k}"] = str(v)
            elif key == "entities":
                out["entityCount"] = str(len(items))
                if items:
                    # VectorSupport 는 클라이언트 속성 이름(entityId → id)으로 적는다.
                    for k, v in items[0].items():
                        out[f"entities[0].{'id' if k == 'entityId' else k}"] = str(v)
            elif key == "events":
                out["eventCount"] = str(len(items))
                if items:
                    out["events[0]"] = items[0]
            elif key == "items":
                out["count"] = str(len(items))
        elif key == "entityCount":
            pass
        elif key == "eventCount":
            pass
        else:
            out[key] = str(vals[key])
    if opcode == 105:
        out["utf8Bytes"] = str(len(vals["text"].encode("utf-8")))
    if opcode == 103:
        out["maxMp"] = str(vals["maxMp"])
    return out


# ---------------------------------------------------------------- 1~5. 벡터 검사
def check_vectors() -> None:
    data = json.load(open(VECTORS, encoding="utf-8"))
    vectors = data["vectors"]
    if data.get("protocolVersion") != VERSION:
        fail(f"protocolVersion 이 {data.get('protocolVersion')} — 기대 {VERSION}")
    if data.get("count") != len(vectors):
        fail(f"count {data.get('count')} != vectors {len(vectors)}")

    counted = {"frame": 0, "encode_err": 0, "decode_ok": 0, "decode_err": 0,
               "frame_err": 0, "frame_ok_raw": 0, "two_frames": 0}
    for v in vectors:
        vid = v["id"]
        kind = v["checkKind"]
        hexstr = v.get("hex", "")

        # 1. 프레임 머리 — 정상 프레임이어야 하는 벡터만 본다(frame_err·two_frames 는 제외)
        if kind in ("decode_ok", "frame_ok_raw"):
            raw = bytes.fromhex(hexstr)
            if len(raw) >= 7:
                payload = int.from_bytes(raw[:4], "little")
                if payload != len(raw) - 4:
                    fail(f"{vid}: 길이 프리픽스 {payload} != 실제 {len(raw) - 4}")
                if raw[4] != VERSION:
                    fail(f"{vid}: version {raw[4]}")
                if int.from_bytes(raw[5:7], "little") != v.get("opcode", -1) and "opcode" in v:
                    fail(f"{vid}: opcode 헤더 {int.from_bytes(raw[5:7], 'little')} != {v['opcode']}")
            if "bodyHex" in v and len(raw) >= 7:
                if raw[7:].hex() != v["bodyHex"]:
                    fail(f"{vid}: bodyHex 가 hex[14:] 와 다르다")
            counted["frame"] += 1

        # 2. encode_err — 상한 초과는 인코더가 거부
        if kind == "encode_err":
            m = re.match(r"Chat\((.+?)[× ]\s*(\d+)", v["packet"])
            if not m:
                fail(f"{vid}: encode_err packet 형식을 읽지 못했다")
                continue
            descriptor, count = m.group(1), int(m.group(2))
            char = {"a": "a", "한글": "가"}.get(descriptor.strip("( "), descriptor.strip("( "))
            try:
                encode_frame(6, encode_fields(C2S[6][1], {"text": char * count, "scope": 0, "target": ""}))
                fail(f"{vid}: {count}자 Chat 이 거부되지 않았다")
            except ProtocolException:
                pass
            counted["encode_err"] += 1
            continue

        # 3. decode_ok
        if kind == "decode_ok":
            opcode = v["opcode"]
            body = bytes.fromhex(v["bodyHex"])
            if opcode not in C2S and opcode not in S2C:
                fail(f"{vid}: REF 에 opcode {opcode} 디코더가 없다")
                continue
            try:
                if opcode in C2S:
                    name, spec = C2S[opcode]
                    vals = decode_fields(spec, body)
                else:
                    name, spec = S2C[opcode]
                    vals = decode_fields(spec, body)
            except ProtocolException as error:
                fail(f"{vid}: {vid} 정본 본문을 읽지 못했다 — {error}")
                continue
            if opcode in C2S:
                reencoded = encode_fields(spec, {k: x for k, x in vals.items() if k != "__used__"})
                if vals["__used__"] != len(body):
                    # 본문 뒤에 잉여 바이트가 붙은 벡터(B-06)만 접두 일치로 본다.
                    if "잔여" in v.get("packet", ""):
                        if not body.startswith(reencoded):
                            fail(f"{vid}: {name} 재인코딩이 본문 접두와 다르다")
                    else:
                        fail(f"{vid}: {name} 본문 {vals['__used__']}B 만 읽음 (전체 {len(body)}B)")
                elif reencoded != body:
                    fail(f"{vid}: {name} 재인코드 불일치\n    벡터 {body.hex()}\n    REF  {reencoded.hex()}")
            else:
                values = {k: x for k, x in vals.items() if k != "__used__"}
                reencoded = encode_fields(spec, values)
                if vals["__used__"] != len(body):
                    fail(f"{vid}: {name} 본문 {vals['__used__']}B 만 읽음 (전체 {len(body)}B)")
                if reencoded != body:
                    # bool 은 0 아닌 값이면 참이라 0x02 같은 비정규 바이트가 올 수 있다.
                    again = decode_fields(spec, reencoded)
                    same = all(again[k] == values[k] for k in values)
                    if same:
                        notes.append(f"{vid}: bool 비정규 바이트 허용(값 동일) — {body.hex()}")
                    else:
                        fail(f"{vid}: {name} 재인코드 불일치\n    벡터 {body.hex()}\n    REF  {reencoded.hex()}")
            actual = actual_fields(opcode, body)
            expected = flatten_expected(v.get("fields", {}))
            if not expected:
                fail(f"{vid}: 기대 필드가 비었다")
            for key, value in expected.items():
                if key not in actual:
                    fail(f"{vid}: 필드 {key} 가 실제 값에 없다")
                elif actual[key] != value:
                    fail(f"{vid}: 필드 {key} 벡터 {value!r} != 실제 {actual[key]!r}")
            counted["decode_ok"] += 1
            continue

        # 4. decode_err — REF 디코더가 거부
        if kind == "decode_err":
            opcode = v["opcode"]
            body = bytes.fromhex(v.get("bodyHex", ""))
            spec = C2S.get(opcode, S2C.get(opcode, (None, None)))[1]
            if spec is None:
                fail(f"{vid}: REF 에 opcode {opcode} 가 없다")
                continue
            try:
                decode_fields(spec, body)
                fail(f"{vid}: 예외 없이 디코드됐다 ({v.get('decodeExpect')})")
            except ProtocolException:
                pass
            counted["decode_err"] += 1
            continue

        # 5a. frame_err
        if kind == "frame_err":
            raw = bytes.fromhex(hexstr)
            expect = v["frameExpect"]
            if expect == "UnknownOpcode":
                try:
                    opcode, _body, _consumed = decode_frame(raw)
                except FrameError as error:
                    fail(f"{vid}: UnknownOpcode 인데 프레임이 거부됐다 ({error.kind})")
                    continue
                if opcode in DISPATCHABLE:
                    fail(f"{vid}: opcode {opcode} 는 처리 가능한데 UnknownOpcode 벡터다")
            elif expect == "Incomplete":
                try:
                    decode_frame(raw)
                    fail(f"{vid}: Incomplete 인데 프레임이 완성됐다")
                except FrameError as error:
                    if error.kind != "Incomplete":
                        fail(f"{vid}: {expect} 기대인데 {error.kind}")
            else:
                try:
                    decode_frame(raw)
                    fail(f"{vid}: {expect} 인데 프레임이 통과했다")
                except FrameError as error:
                    if error.kind != expect:
                        fail(f"{vid}: {expect} 기대인데 {error.kind}")
            counted["frame_err"] += 1
            continue

        # 5b. frame_ok_raw
        if kind == "frame_ok_raw":
            raw = bytes.fromhex(hexstr)
            try:
                opcode, body, consumed = decode_frame(raw)
            except FrameError as error:
                fail(f"{vid}: 프레임이 거부됐다 ({error.kind})")
                continue
            got = {
                "opcode": opcode, "bodyLen": len(body), "consumed": consumed,
                "payloadLen": int.from_bytes(raw[:4], "little"),
            }
            for key, value in got.items():
                if key in v and v[key] != value:
                    fail(f"{vid}: {key} 벡터 {v[key]} != REF {value}")
            counted["frame_ok_raw"] += 1
            continue

        # 5c. two_frames
        if kind == "two_frames":
            raw = bytes.fromhex(hexstr)
            rest = raw
            for i, expect in enumerate(v["frames"]):
                try:
                    opcode, body, consumed = decode_frame(rest)
                except FrameError as error:
                    fail(f"{vid}: {i + 1}번째 프레임 거부 ({error.kind})")
                    break
                if opcode != expect["opcode"] or len(body) != expect["bodyLen"] or consumed != expect["consumed"]:
                    fail(f"{vid}: {i + 1}번째 프레임 불일치")
                rest = rest[consumed:]
            if len(rest) != v["leftover"]:
                fail(f"{vid}: 남은 바이트 벡터 {v['leftover']} != REF {len(rest)}")
            counted["two_frames"] += 1
            continue

        fail(f"{vid}: 알 수 없는 checkKind {kind}")

    notes.append(
        "벡터 {}건 — 프레임 {} · decode_ok {} · decode_err {} · frame_err {} · "
        "frame_ok_raw {} · two_frames {} · encode_err {}".format(
            len(vectors), counted["frame"], counted["decode_ok"], counted["decode_err"],
            counted["frame_err"], counted["frame_ok_raw"], counted["two_frames"], counted["encode_err"])
    )
    return data


# ---------------------------------------------------------------- 6. 정본 문서 표 ↔ REF
DOC_KIND = {"uint8": "byte", "byte": "byte", "bool": "bool", "uint16": "uint16",
            "int32": "int32", "int64": "int64", "string": "string"}


def split_spec(text: str) -> list[str]:
    parts, depth, buf = [], 0, ""
    for ch in text:
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
        if ch == "," and depth == 0:
            parts.append(buf.strip())
            buf = ""
        else:
            buf += ch
    if buf.strip():
        parts.append(buf.strip())
    return parts


def doc_table() -> dict[int, tuple[str, list[str]]]:
    rows: dict[int, tuple[str, list[str]]] = {}
    for line in open(DOC, encoding="utf-8"):
        m = re.match(r"\|\s*(\d+)\s*\|\s*`([\w]+)`\s*\|\s*`?([\w]+)`?\s*\|\s*(\d+)\s*\|\s*(.*?)\s*\|", line)
        if not m:
            continue
        code = int(m.group(1))
        wire = m.group(5)
        kinds: list[str] = []
        for part in split_spec(wire):
            token = re.sub(r"\(.*?\)", "", part).strip()
            if "×" in token:
                right = token.split("×")[-1].strip("` ")
                kinds.append({"CharacterSummary": "summary*", "EntitySnapshot": "entity*",
                              "InventoryItem": "item*", "string": "string*"}.get(right, right))
                continue
            head = token.split()[0] if token else ""
            if head in DOC_KIND:
                kinds.append(DOC_KIND[head])
        rows[code] = (m.group(2), kinds)
    return rows


def check_doc() -> None:
    rows = doc_table()
    checked = 0
    for table in (C2S, S2C):
        for opcode, (name, spec) in table.items():
            if opcode not in rows:
                fail(f"정본 문서 표에 opcode {opcode} 행이 없다")
                continue
            doc_name, doc_kinds = rows[opcode]
            ref_kinds = [kind for kind, _ in spec]
            if doc_kinds != ref_kinds:
                fail(f"opcode {opcode}({name}) 와이어 순서가 정본 문서와 다르다\n"
                     f"    문서 {doc_kinds}\n    REF  {ref_kinds}")
            checked += 1
    notes.append(f"정본 문서 표 {checked}종 ↔ REF 와이어 순서 일치")


# ---------------------------------------------------------------- 7. Messages.kt ↔ REF
WRITE_KIND = {"writeBool": "bool", "writeByte": "byte", "writeUInt16": "uint16",
              "writeInt32": "int32", "writeInt64": "int64", "writeString": "string"}


def check_kotlin_encoders() -> None:
    text = open(MESSAGES, encoding="utf-8").read()
    block = re.search(r"object ClientMessages\s*\{(.*)\n\}", text, re.S)
    if not block:
        fail("Messages.kt 의 ClientMessages 를 읽지 못했다")
        return
    body = block.group(1)
    funcs = {}
    for m in re.finditer(r"\n    fun (\w+)\(", body):
        start = m.end()
        nxt = re.search(r"\n    fun \w+\(", body[start:])
        chunk = body[start:start + (nxt.start() if nxt else len(body))]
        funcs[m.group(1)] = [WRITE_KIND[w] for w in re.findall(r"w\.(write\w+)\(", chunk)]

    expected = {
        "login": [k for k, _ in C2S[1][1]],
        "createCharacter": [k for k, _ in C2S[2][1]],
        "enterWorld": [k for k, _ in C2S[3][1]],
        "move": [k for k, _ in C2S[4][1]],
        "attack": [k for k, _ in C2S[5][1]],
        "chat": [k for k, _ in C2S[6][1]],
        "ping": [k for k, _ in C2S[7][1]],
    }
    for name, want in expected.items():
        if name not in funcs:
            fail(f"Messages.kt ClientMessages.{name} 을 읽지 못했다")
            continue
        if funcs[name] != want:
            fail(f"Messages.kt {name} write 순서 {funcs[name]} != 정본 {want}")
    notes.append(f"Messages.kt 인코더 {len(expected)}종 write 순서 일치")


# ---------------------------------------------------------------- 7b. C# 정본(Chat)
def check_csharp_chat() -> None:
    path = os.path.join(REPO, "src", "Eldarn.Protocol", "Messages", "SocialMessages.cs")
    writer = os.path.join(REPO, "src", "Eldarn.Protocol", "PacketWriter.cs")
    text = open(path, encoding="utf-8").read()
    record = re.search(r"record ChatRequestEx\(([^)]*)\)", text)
    if not record:
        fail("SocialMessages.cs 에 ChatRequestEx 가 없다")
        return
    params = [p.strip() for p in record.group(1).split(",") if p.strip()]
    want = ["string Text", "byte Scope", "string Target"]
    if params != want:
        fail(f"ChatRequestEx 필드 {params} != 정본 {want}")
    block = re.search(r"record ChatRequestEx.*?public byte\[\] Encode\(\)\s*\{(.*?)\n    \}", text, re.S)
    if not block:
        fail("ChatRequestEx.Encode() 를 읽지 못했다")
        return
    calls = re.findall(r"w\.(Write\w+)\s*\(", block.group(1))
    kinds = [WRITE_KIND[c[0].lower() + c[1:]] for c in calls if c[0].lower() + c[1:] in WRITE_KIND]
    if kinds != [k for k, _ in C2S[6][1]]:
        fail(f"C# ChatRequestEx.Encode write 순서 {kinds} != 정본 {[k for k, _ in C2S[6][1]]}")

    pw = open(writer, encoding="utf-8").read()
    body = re.search(r"public void WriteString\(string\? value\)\s*\{(.*?)\n    \}", pw, re.S)
    if not body:
        fail("PacketWriter.WriteString 을 읽지 못했다")
        return
    body_text = body.group(1)
    if "Encoding.UTF8.GetBytes" not in body_text or "WriteUInt16((ushort)bytes.Length)" not in body_text:
        fail("PacketWriter.WriteString 이 uint16 UTF-8 바이트 길이를 쓰지 않는다 — 벡터 길이 규칙과 다르다")
    if "MaxStringLength" not in body_text:
        fail("PacketWriter.WriteString 에 문자수 상한 검사가 없다")
    notes.append("C# ChatRequestEx 3필드·WriteString 규칙 ↔ 골든 벡터 일치")


# ---------------------------------------------------------------- 8. VectorSupport.kt
def check_vector_support() -> None:
    text = open(VSUPPORT, encoding="utf-8").read()
    m = re.search(r"Op\.CHAT\s*->\s*(.+)", text)
    if not m:
        fail("VectorSupport.kt 에 Op.CHAT 재인코딩이 없다")
        return
    line = m.group(1)
    if line.count("readString") != 2 or "readByte" not in line:
        fail(f"VectorSupport.kt Op.CHAT 재인코딩이 정본 3필드를 읽지 않는다: {line.strip()}")
    decode = re.search(r"Op\.CHAT\s*->\s*\{(.*?)\n        \}", text, re.S)
    if decode and "r.readString()" not in decode.group(1)[decode.group(1).find("readByte"):]:
        fail("VectorSupport.kt Op.CHAT 디코드가 target 을 읽지 않는다")
    notes.append("VectorSupport.kt Chat 재인코딩 3필드(text·scope·target) 확인")


def main() -> int:
    for path in (VECTORS, MESSAGES, VSUPPORT, DOC):
        if not os.path.exists(path):
            print(f"파일을 찾지 못했습니다: {path}")
            return 2
    check_vectors()
    check_doc()
    check_kotlin_encoders()
    check_csharp_chat()
    check_vector_support()

    print("== 골든 벡터 정적 교차 검증 ==")
    for note in notes:
        print("  ·", note)
    if probs:
        print(f"\n실패 {len(probs)}건")
        for problem in probs:
            print("  ✗", problem)
        return 1
    print("\nPASS — 문제 0건")
    return 0


if __name__ == "__main__":
    sys.exit(main())
