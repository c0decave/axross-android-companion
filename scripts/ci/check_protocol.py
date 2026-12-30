#!/usr/bin/env python3
"""The machine-readable protocol checked against itself (CI, before a build).

    python3 -I scripts/ci/check_protocol.py

- protocol/schema/protocol-v2.schema.json is valid JSON whose $refs all
  resolve, with params and result for every method and data for every
  event;
- protocol/fixtures/relay.json (the sealed adb relay's frames, docs/PROTOCOL.md
  section 14) decodes as it says with a reader of its own here, every error
  case is refused, and section 14 names every frame type and reason code;
- protocol/fixtures/frames.json decodes as it says (with the reference
  client's codec);
- every 'ok' case of protocol/fixtures/requests.json validates against its
  method's params schema; every error is a known code;
- every step of protocol/fixtures/sessions/*.json validates: client frames
  as requests with their params, companion frames as responses (with the
  result of the method they answer) or events (with their data), the phone
  answers and events likewise ("*", the fixtures' wildcard, passes); an
  error's data against x-error-data where the method defines it (revision
  2: sms.status's not_found by client_ref carries {store, dropped_through},
  and every such answer in a revision-2 session has it); the phone has a
  token, and every hello names it by its token_id unless the session
  expects unknown_token; a phone_clock step moves the phone's clock;
- docs/PROTOCOL.md names every method, event and error code of the schema.

A small validator for the subset of JSON Schema the file uses (type,
properties, required, items, enum, const, pattern, minimum, maximum,
minLength, maxLength, minItems, maxItems, oneOf, anyOf, allOf, not, $ref). Exits 1
with one line per finding.
"""
import hashlib
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent.parent
sys.path.insert(0, str(Path(__file__).resolve().parent))
import companion_client  # noqa: E402  (the codec under test)

SCHEMA = json.loads((ROOT / "protocol/schema/protocol-v2.schema.json").read_text(encoding="utf-8"))
problems = []
# (while the session fixtures are checked: "*" stands for any value)
wildcard = False


def resolve(ref):
    if not ref.startswith("#/$defs/"):
        raise ValueError(f"unsupported $ref {ref}")
    return SCHEMA["$defs"][ref[len("#/$defs/"):]]


def type_ok(value, t):
    if isinstance(t, list):
        return any(type_ok(value, x) for x in t)
    return {
        "object": isinstance(value, dict),
        "array": isinstance(value, list),
        "string": isinstance(value, str),
        "integer": isinstance(value, int) and not isinstance(value, bool),
        "number": isinstance(value, (int, float)) and not isinstance(value, bool),
        "boolean": isinstance(value, bool),
        "null": value is None,
    }[t]


def errors(value, schema, path="$"):
    """The ways value fails schema (empty: it validates)."""
    out = []
    if wildcard and value == "*":
        return out
    if "$ref" in schema:
        out += errors(value, resolve(schema["$ref"]), path)
    if "type" in schema and not type_ok(value, schema["type"]):
        return out + [f"{path}: not {schema['type']}"]
    if "const" in schema and value != schema["const"]:
        out.append(f"{path}: not {schema['const']!r}")
    if "enum" in schema and value not in schema["enum"]:
        out.append(f"{path}: {value!r} not in {schema['enum']}")
    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if "minimum" in schema and value < schema["minimum"]:
            out.append(f"{path}: below {schema['minimum']}")
        if "maximum" in schema and value > schema["maximum"]:
            out.append(f"{path}: above {schema['maximum']}")
    if isinstance(value, str):
        if "pattern" in schema and not re.search(schema["pattern"], value):
            out.append(f"{path}: does not match {schema['pattern']}")
        n = len(value.encode("utf-16-le")) // 2
        if n < schema.get("minLength", 0) or n > schema.get("maxLength", 1 << 62):
            out.append(f"{path}: length {n} out of range")
    if isinstance(value, list):
        if len(value) < schema.get("minItems", 0) or len(value) > schema.get("maxItems", 1 << 62):
            out.append(f"{path}: {len(value)} items out of range")
        if "items" in schema:
            for i, item in enumerate(value):
                out += errors(item, schema["items"], f"{path}[{i}]")
    if isinstance(value, dict):
        for key in schema.get("required", []):
            if key not in value:
                out.append(f"{path}: no {key}")
        for key, sub in schema.get("properties", {}).items():
            if key in value:
                out += errors(value[key], sub, f"{path}.{key}")
    if "allOf" in schema:
        for sub in schema["allOf"]:
            out += errors(value, sub, path)
    if "anyOf" in schema and not any(not errors(value, s, path) for s in schema["anyOf"]):
        out.append(f"{path}: matches none of anyOf")
    if "oneOf" in schema:
        n = sum(1 for s in schema["oneOf"] if not errors(value, s, path))
        if n != 1:
            out.append(f"{path}: matches {n} of oneOf")
    if "not" in schema and not errors(value, schema["not"], path):
        out.append(f"{path}: matches 'not'")
    return out


def check(value, schema, where):
    for e in errors(value, schema):
        problems.append(f"{where}: {e}")


def all_refs(node):
    if isinstance(node, dict):
        for k, v in node.items():
            if k == "$ref":
                yield v
            else:
                yield from all_refs(v)
    elif isinstance(node, list):
        for v in node:
            yield from all_refs(v)


def check_schema():
    for ref in all_refs(SCHEMA):
        try:
            resolve(ref)
        except (KeyError, ValueError):
            problems.append(f"schema: $ref {ref} does not resolve")
    for name, m in SCHEMA["x-methods"].items():
        if set(m) != {"params", "result"}:
            problems.append(f"schema: x-methods.{name} needs params and result")
    for method, codes in SCHEMA.get("x-error-data", {}).items():
        if method not in SCHEMA["x-methods"]:
            problems.append(f"schema: x-error-data names the unknown method {method}")
        for code in codes:
            if code not in SCHEMA["x-error-codes"]:
                problems.append(f"schema: x-error-data.{method} names the unknown error code {code}")


def check_frames():
    doc = json.loads((ROOT / "protocol/fixtures/frames.json").read_text(encoding="utf-8"))
    for case in doc["frames"]:
        where = f"frames.json {case['name']!r}"
        data = bytes.fromhex(case["hex"])
        try:
            frames = companion_client.parse_frames(data)
        except companion_client.ProtocolError:
            if "error" not in case:
                problems.append(f"{where}: does not decode")
            continue
        if "error" in case:
            problems.append(f"{where}: decodes, but should be a protocol error")
            continue
        if len(frames) != 1:
            problems.append(f"{where}: {len(frames)} frames")
            continue
        f = frames[0]
        if case["kind"] == "json":
            if f != ("json", case["json"]):
                problems.append(f"{where}: decodes to {f!r}")
            check(case["json"], SCHEMA, where)
        elif f != ("blob", case["blob"], case["last"], bytes.fromhex(case["data_hex"])):
            problems.append(f"{where}: decodes to {f!r}")


def params_schema(method):
    m = SCHEMA["x-methods"].get(method)
    return m["params"] if m else None


def check_requests():
    doc = json.loads((ROOT / "protocol/fixtures/requests.json").read_text(encoding="utf-8"))
    names = set()
    for case in doc["cases"]:
        where = f"requests.json {case['name']!r}"
        if case["name"] in names:
            problems.append(f"{where}: name used twice")
        names.add(case["name"])
        if case["expect"] == "ok":
            schema = params_schema(case["method"])
            if schema is None:
                problems.append(f"{where}: no such method in the schema")
            else:
                check(case["params"], schema, where)
        elif case["expect"] not in SCHEMA["x-error-codes"]:
            problems.append(f"{where}: unknown error code {case['expect']}")


def token_id(token):
    return hashlib.sha256(token.encode("ascii")).hexdigest()[:32]


def check_sessions():
    global wildcard
    wildcard = True
    for path in sorted((ROOT / "protocol/fixtures/sessions").glob("*.json")):
        doc = json.loads(path.read_text(encoding="utf-8"))
        name = path.name
        methods = {}
        token = doc["phone"].get("token")
        if not isinstance(token, str) or not re.fullmatch(r"[0-9a-f]{64}", token):
            problems.append(f"{name}: phone.token is not 64 lowercase hex characters")
            token = ""
        codes = {s["companion"]["error"]["code"] for s in doc["steps"]
                 if "companion" in s and s["companion"].get("ok") is False}
        revision = doc["phone"]["hello"].get("revision", 0)
        params_of = {}
        for i, step in enumerate(doc["steps"]):
            frame = step.get("client", {})
            if frame.get("method") == "hello" and "token_id" in frame.get("params", {}):
                if (frame["params"]["token_id"] == token_id(token)) == ("unknown_token" in codes):
                    problems.append(f"{name} step {i}: token_id and the expected unknown_token disagree")
        hello = doc["phone"]["hello"]
        check(dict(hello, protocol=2, auth={"companion_nonce": "0" * 64, "proof": "0" * 64}),
              SCHEMA["x-methods"]["hello"]["result"], f"{name} phone.hello")
        for method, lst in doc["phone"]["answers"].items():
            if method not in SCHEMA["x-methods"]:
                problems.append(f"{name}: answers for unknown method {method}")
                continue
            for i, ans in enumerate(lst):
                where = f"{name} phone.answers.{method}[{i}]"
                if "result" in ans:
                    result = dict(ans["result"])
                    if "blob" in ans:
                        result[ans["blob"]["key"]] = {"blob": 1, "size": len(bytes.fromhex(ans["blob"]["hex"])), "mime": ans["blob"]["mime"]}
                    check(result, SCHEMA["x-methods"][method]["result"], where)
                else:
                    check({"id": 1, "ok": False, "error": ans["error"]}, SCHEMA, where)
                    if ans["error"]["code"] not in SCHEMA["x-error-codes"]:
                        problems.append(f"{where}: unknown error code")
                for ev in ans.get("events", []):
                    check_event(ev, f"{where} event")
        for i, step in enumerate(doc["steps"]):
            where = f"{name} step {i}"
            if "client" in step:
                frame = step["client"]
                check(frame, SCHEMA["$defs"]["Request"], where)
                methods[frame["id"]] = frame["method"]
                params_of[frame["id"]] = frame.get("params", {})
                expected = next((s["companion"] for s in doc["steps"][i + 1:]
                                 if "companion" in s and s["companion"].get("id") == frame["id"]), None)
                if expected is not None and expected.get("ok") is True and frame["method"] in SCHEMA["x-methods"]:
                    check(frame.get("params", {}), SCHEMA["x-methods"][frame["method"]]["params"], where + " params")
            elif "companion" in step:
                frame = step["companion"]
                if "event" in frame:
                    if frame["data"] != "*":
                        check_event(frame, where, partial=True)
                elif frame.get("ok") is False:
                    code = frame["error"]["code"]
                    if code not in SCHEMA["x-error-codes"]:
                        problems.append(f"{where}: unknown error code")
                    method = methods.get(frame["id"])
                    data_schema = SCHEMA.get("x-error-data", {}).get(method, {}).get(code)
                    if data_schema is not None and method == "sms.status" and "client_ref" in params_of.get(frame["id"], {}):
                        if "data" in frame["error"]:
                            check(frame["error"]["data"], data_schema, where + " error.data")
                        elif revision >= 2:
                            problems.append(f"{where}: sms.status's not_found by client_ref has no data (revision 2)")
                elif frame.get("ok") is True and frame["result"] not in ("=phone",):
                    method = methods.get(frame["id"])
                    result = {k: v for k, v in frame["result"].items() if v != "*"}
                    if method and not any(v == "*" for v in frame["result"].values()):
                        check(result, SCHEMA["x-methods"][method]["result"], where)
            elif "phone_event" in step:
                check_event(step["phone_event"], where)
            elif "phone_clock" in step:
                c = step["phone_clock"]
                if not isinstance(c, dict) or set(c) != {"advance_ms"} or not isinstance(c["advance_ms"], int) \
                        or isinstance(c["advance_ms"], bool):
                    problems.append(f"{where}: phone_clock is {{\"advance_ms\": <integer>}}")
            elif not any(k in step for k in ("client_text", "client_hex", "client_blob", "companion_blob", "companion_closes")):
                problems.append(f"{where}: unknown step {sorted(step)}")
    wildcard = False


def check_event(ev, where, partial=False):
    schema = SCHEMA["x-events"].get(ev["event"])
    if schema is None:
        problems.append(f"{where}: unknown event {ev['event']}")
        return
    if partial and any(v == "*" for v in ev["data"].values()):
        return
    check(ev["data"], schema, where)


def check_doc():
    text = (ROOT / "docs/PROTOCOL.md").read_text(encoding="utf-8")
    for kind, names in (("method", SCHEMA["x-methods"]), ("event", SCHEMA["x-events"]), ("error code", SCHEMA["x-error-codes"])):
        for n in names:
            if not re.search(r"`" + re.escape(n) + r"`", text):
                problems.append(f"docs/PROTOCOL.md: the {kind} {n} is not described")


RELAY_TYPES = {1: "OPEN", 2: "OPENED", 3: "DATA", 4: "CREDIT", 5: "FIN", 6: "RST", 7: "PING", 8: "PONG"}
MAX_STREAMS = 4
ENDED_STREAMS_MAX = 256
ENDED_FRAMES_MAX = 64
RELAY_FIRST = {1: "STLS", 2: "AUTH", 3: "CNXN"}
FRAME_COST_MIN = 256
RELAY_CODES = ["refused", "timeout", "not_adb", "policy", "adbd_closed", "reset", "shutdown", "protocol", "internal"]


def relay_decode(p):
    """One relay frame's payload (type u8, sid u16, body), strictly; (fields) or an error text."""
    if len(p) < 3 or len(p) > 3 + 16384:
        return None, "length"
    t, sid, body = p[0], int.from_bytes(p[1:3], "big"), p[3:]
    name = RELAY_TYPES.get(t)
    if name is None:
        return None, "type"
    if name in ("PING", "PONG"):
        if sid != 0 or len(body) != 8:
            return None, "ping"
        return {"type": name, "sid": 0, "token": body.hex()}, None
    if sid == 0:
        return None, "sid 0"
    f = {"type": name, "sid": sid}
    if name == "OPEN":
        if len(body) != 7 or body[2] != 0 or body[:2] == b"\0\0" or int.from_bytes(body[3:], "big") < FRAME_COST_MIN:
            return None, "open"
        f.update(port=int.from_bytes(body[:2], "big"), credit=int.from_bytes(body[3:], "big"))
    elif name == "OPENED":
        if len(body) != 5 or body[0] not in RELAY_FIRST or int.from_bytes(body[1:], "big") < FRAME_COST_MIN:
            return None, "opened"
        f.update(first=RELAY_FIRST[body[0]], credit=int.from_bytes(body[1:], "big"))
    elif name == "DATA":
        if not 1 <= len(body) <= 16384:
            return None, "data"
        f.update(data=body)
    elif name == "CREDIT":
        if len(body) != 4 or body == b"\0\0\0\0":
            return None, "credit"
        f.update(credit=int.from_bytes(body, "big"))
    elif name == "FIN":
        if body:
            return None, "fin"
    elif name == "RST":
        if not 1 <= len(body) <= 121 or not 1 <= body[0] <= 9:
            return None, "rst"
        try:
            text = body[1:].decode("utf-8")
        except UnicodeDecodeError:
            return None, "rst text"
        # control characters, exactly: U+0000..U+001F, U+007F, U+0080..U+009F
        if any(ord(c) <= 0x1F or 0x7F <= ord(c) <= 0x9F for c in text):
            return None, "rst text"
        f.update(code=body[0], text=text)
    return f, None


class RelayModel:
    """The phone's rules for the frames it is sent, kept as small as they can be (docs/PROTOCOL.md section 14).

    Written from the document, not from the Java: it is what the script fixtures are replayed against, so a
    rule that the document and the companion's code disagree on shows up as a script that one of them fails.
    """

    def __init__(self, window):
        self.window = window
        self.streams = {}
        self.last_sid = 0
        self.mode = "ok"      # adbd: ok, stall, fail_write, reset_in_write, refuse
        self.ended = False

    def cost(self, n):
        return max(n, FRAME_COST_MIN)

    def live(self):
        return sum(1 for s in self.streams.values() if s["state"] == "open")

    def _end(self, s, code, tolerate_open):
        """This side ended the stream with an RST: what may still arrive (late frames)."""
        s.update(state="linger", late_data=s["recv_allowed"], late_credit=s["on_wire"], late_fin=1,
                 late_opened=0, late_other=0)

    def _finish(self, s):
        """Both FINs: the stream is done; only CREDIT for what was sent may still arrive."""
        s.update(state="linger", late_data=0, late_credit=s["on_wire"], late_fin=0, late_opened=0, late_other=0)

    def inbound(self, frame):
        """One frame from the computer: None when accepted, else the reason the session ends."""
        t = frame["type"]
        if t in ("PING", "PONG"):
            return None
        if t == "OPEN":
            if frame["sid"] <= self.last_sid:
                return "stream id not above the last one"
            if frame["credit"] > self.window:
                return "OPEN credit above the window"
            if sum(1 for s in self.streams.values() if s["state"] == "linger") >= ENDED_STREAMS_MAX:
                return "too many streams opened"
            self.last_sid = frame["sid"]
            s = dict(state="open", recv_allowed=self.window, on_wire=0, fin_recv=False, fin_sent=False, owed=0)
            self.streams[frame["sid"]] = s
            if self.live() > MAX_STREAMS or self.mode == "refuse":
                s["state"] = "open"
                self._end(s, 4 if self.mode != "refuse" else 1, False)
            return None
        s = self.streams.get(frame["sid"])
        if s is None:
            return t + " for an unknown stream"
        if s["state"] == "linger":
            if t != "DATA":
                s["late_other"] += 1
                if s["late_other"] > ENDED_FRAMES_MAX:
                    return "too many late frames"
            if t == "DATA":
                c = self.cost(len(frame["data"]))
                if c > s["late_data"]:
                    return "late DATA beyond the credit given"
                s["late_data"] -= c
            elif t == "CREDIT":
                if frame["credit"] > s["late_credit"]:
                    return "late CREDIT beyond what was sent"
                s["late_credit"] -= frame["credit"]
            elif t == "FIN":
                if s["late_fin"] <= 0:
                    return "late FIN twice"
                s["late_fin"] -= 1
            elif t == "RST":
                del self.streams[frame["sid"]]
            else:
                return t + " for a stream that ended"
            return None
        if t == "OPENED":
            return "OPENED to the phone"
        if t == "DATA":
            if s["fin_recv"]:
                return "DATA after FIN"
            c = self.cost(len(frame["data"]))
            if c > s["recv_allowed"]:
                return "DATA beyond the credit given"
            s["recv_allowed"] -= c
            if self.mode in ("fail_write", "reset_in_write"):
                self._end(s, 6, False)
            else:
                s["owed"] += c
            return None
        if t == "CREDIT":
            if frame["credit"] > s["on_wire"]:
                return "CREDIT beyond what was sent"
            s["on_wire"] -= frame["credit"]
            return None
        if t == "FIN":
            if s["fin_recv"]:
                return "second FIN"
            s["fin_recv"] = True
            if s["fin_sent"]:
                self._finish(s)
            return None
        if t == "RST":
            del self.streams[frame["sid"]]
            return None
        return "unexpected " + t

    def outbound(self, step):
        """What the phone sent (a script's 'out'): the counters that the next inbound frames are held to."""
        o = step["out"]
        s = self.streams.get(o.get("sid"))
        if o["type"] == "DATA" and s is not None:
            s["on_wire"] += self.cost(o["len"])
        elif o["type"] == "CREDIT" and s is not None:
            # (the batching rule: only what was written, at least window/4 at a time unless the peer's FIN came)
            if o["credit"] > s["owed"]:
                return f"the script says CREDIT {o['credit']} for stream {o['sid']}, the model owes {s['owed']}"
            if o["credit"] < self.window // 4 and not s["fin_recv"]:
                return f"the script says a CREDIT of {o['credit']}, below window/4 before the peer's FIN"
            s["owed"] -= o["credit"]
            s["recv_allowed"] += o["credit"]
        elif o["type"] == "FIN" and s is not None:
            s["fin_sent"] = True
            if s["fin_recv"]:
                self._finish(s)
        elif o["type"] == "RST" and s is not None and s["state"] != "linger":
            return f"the script says RST for stream {o['sid']} but the model has not ended it"
        return None


def run_script(script):
    where = f"relay.json script {script['name']!r}"
    cfg = script.get("config", {})
    m = RelayModel(cfg.get("window", 16384))
    for i, step in enumerate(script["steps"]):
        at = f"{where} step {i}"
        if "in" in step:
            raw = bytes.fromhex(step["in"])
            f, err = relay_decode(raw)
            for n in range(step.get("repeat", 1)):
                if err:
                    why = err
                else:
                    why = m.inbound(f)
                want = step.get("expect")
                last = n == step.get("repeat", 1) - 1
                if want == "protocol_error" and last:
                    if not why:
                        problems.append(f"{at}: the model accepts it, the script says it ends the session")
                    return
                if why:
                    problems.append(f"{at}: repetition {n}: the model ends the session ({why}), the script says it is accepted")
                    return
        elif "out" in step:
            why = m.outbound(step)
            if why:
                problems.append(f"{at}: {why}")
        elif "adbd" in step:
            if step["adbd"] in ("stall", "fail_write", "reset_in_write", "refuse"):
                m.mode = step["adbd"]
            elif step["adbd"] not in ("say", "eof"):
                problems.append(f"{at}: unknown adbd action {step['adbd']!r}")
        elif "wait_ms" not in step:
            problems.append(f"{at}: unknown step")


def check_scripts(doc):
    names = set()
    for script in doc.get("scripts", []):
        if script["name"] in names:
            problems.append(f"relay.json script {script['name']!r}: name used twice")
        names.add(script["name"])
        run_script(script)
    if len(names) < 29:
        problems.append("relay.json: fewer scripts than the stateful rules need")
    for rule in ("late_credit_after_both_fins", "credit_returned_in_quarters_of_the_window_small_frames",
                 "credit_batches_count_cost_not_length", "credit_returned_as_length_instead_of_cost_stalls_the_sender",
                 "late_non_data_frames_are_counted_per_stream", "credit_for_bytes_never_sent", "tiny_data_cost_256", "late_frames_after_a_phone_reset_are_bounded_by_bytes",
                 "stream_ids_strictly_rising", "a_reset_taken_by_a_write_is_rst_not_fin", "fifth_stream_is_reset_with_policy"):
        if rule not in names:
            problems.append(f"relay.json: no script {rule}")


def enable_decide(state, request):
    """relay.enable, written from docs/PROTOCOL.md section 14 alone: (expect, field, data)."""
    def integer(v):
        return isinstance(v, int) and not isinstance(v, bool)
    if not state.get("authenticated", True):
        return "handshake_required", None, None
    if not integer(request.get("ver")) or request["ver"] != 1:
        return "bad_request", "ver", None
    for key in ("silence_ms", "window"):
        if key in request and not (integer(request[key]) and 0 <= request[key] <= 2147483647):
            return "bad_request", key, None
    if not state.get("sealed", True):
        return "denied", None, None
    if not state.get("pin_current", True):
        return "denied", None, None
    if state.get("relay_enabled", False):
        return "busy", None, {"reason": "already_enabled"}
    if not state.get("switch", True):
        return "opt_in_required", None, {"optin": "relay"}
    if not state.get("adbd_secure", True):
        return "unavailable", None, {"reason": "adbd_not_secure"}
    if not state.get("notifications", True):
        return "unavailable", None, {"reason": "notifications_off"}
    if state.get("other_relay_sessions", 0) >= 2:
        return "busy", None, {"reason": "relay_sessions"}
    return "ok", None, None


def check_enable(doc):
    enable = doc.get("enable")
    if not enable:
        problems.append("relay.json: no 'enable' cases (every answer of relay.enable)")
        return
    seen = set()
    for case in enable["cases"]:
        where = f"relay.json enable {case['name']!r}"
        state = dict(enable["default_state"])
        state.update(case["state"])
        expect, field, data = enable_decide(state, case["request"])
        if expect != case["expect"]:
            problems.append(f"{where}: the model says {expect}, the fixture {case['expect']}")
        if case.get("field") != field:
            problems.append(f"{where}: field {field!r}, the fixture says {case.get('field')!r}")
        if case.get("data") != data:
            problems.append(f"{where}: data {data!r}, the fixture says {case.get('data')!r}")
        seen.add((expect, (data or {}).get("reason") or (data or {}).get("optin")))
    # (the order is pinned: every adjacent pair of the document's rules has a case in which both fail)
    rules = [("authenticated", lambda st: not st["authenticated"]), ("sealed", lambda st: not st["sealed"]),
             ("pin_current", lambda st: not st["pin_current"]), ("relay_enabled", lambda st: st["relay_enabled"]),
             ("switch", lambda st: not st["switch"]), ("adbd_secure", lambda st: not st["adbd_secure"]),
             ("notifications", lambda st: not st["notifications"]),
             ("other_relay_sessions", lambda st: st["other_relay_sessions"] >= 2)]
    failing = []
    for case in enable["cases"]:
        st = dict(enable["default_state"])
        st.update(case["state"])
        failing.append({i for i, (_, fails) in enumerate(rules) if fails(st)})
    for i in range(len(rules) - 1):
        if not any(i in f and i + 1 in f for f in failing):
            problems.append(f"relay.json enable: no case in which both {rules[i][0]} and {rules[i + 1][0]} fail (the order is not pinned)")
    for want in [("ok", None), ("handshake_required", None), ("bad_request", None), ("denied", None), ("busy", "already_enabled"),
                 ("opt_in_required", "relay"), ("unavailable", "adbd_not_secure"), ("unavailable", "notifications_off"),
                 ("busy", "relay_sessions")]:
        if want not in seen:
            problems.append(f"relay.json enable: no case for {want}")


def check_end_reasons(doc):
    """The reasons the phone gives for ending a relay: in the fixture, in RelayEnd.java and in section 14, the same."""
    block = doc.get("end_reasons")
    if not block:
        problems.append("relay.json: no 'end_reasons'")
        return
    names = [r["reason"] for r in block["reasons"]]
    java = (ROOT / "android/app/src/main/java/io/github/c0decave/axross/companion/relay/RelayEnd.java").read_text(encoding="utf-8")
    in_java = re.findall(r'public static final String [A-Z_]+ = "([a-z_]+)";', java)
    if sorted(names) != sorted(in_java):
        problems.append(f"relay.json end_reasons {sorted(names)} differ from RelayEnd.java {sorted(in_java)}")
    text = (ROOT / "docs/PROTOCOL.md").read_text(encoding="utf-8")
    for r in block["reasons"]:
        if r["rst_text"] != r["reason"] or r["closing"] != "relay_" + r["reason"]:
            problems.append(f"relay.json end_reasons {r['reason']}: the RST text is the reason, closing is relay_<reason>")
        if "`" + r["reason"] + "`" not in text:
            problems.append(f"docs/PROTOCOL.md does not name the end reason `{r['reason']}`")
    quiet = sorted(r["reason"] for r in block["reasons"] if r["no_auto_reconnect"])
    if quiet != ["forgotten", "stopped_by_user", "switched_off"]:
        problems.append(f"relay.json end_reasons: the reasons without an automatic reconnect are {quiet}")
    non_relay = block.get("closing_non_relay") or {}
    if non_relay.get("closing") != ["forgotten"] or non_relay.get("treat_as") != "forgotten" or not non_relay.get("no_auto_reconnect"):
        problems.append("relay.json end_reasons: closing_non_relay must say the bare 'forgotten' is treated as forgotten, no auto reconnect")
    policy = block.get("rst_policy") or {}
    if policy.get("code") != 4 or policy.get("ends_session") is not False or policy.get("computer_may_conclude_switch_off") is not False:
        problems.append("relay.json end_reasons: rst_policy must be code 4, ends no session, and tell nothing about the switch")
    backoff = block.get("fgs_timeout_backoff") or {}
    if backoff.get("delays_s") != [30, 120, 600] or backoff.get("max_tries") != 3 or len(backoff["delays_s"]) != backoff.get("max_tries"):
        problems.append("relay.json end_reasons: fgs_timeout_backoff must be 30, 120, 600 s and 3 tries")
    for phrase in ("What `RST(policy)` means", "The backoff after `fgs_timeout`", "after 30 s, then\n  after 120 s, then after 600 s",
                   "the bare\n`forgotten`", "`forgotten` all the same"):
        if phrase not in text:
            problems.append(f"docs/PROTOCOL.md: the rule {phrase!r} is missing (relay.json end_reasons says it)")
    if "must NOT reconnect the relay by itself after `stopped_by_user`, `switched_off` or `forgotten`" not in text:
        problems.append("docs/PROTOCOL.md: the rule that buddy must not reconnect after stopped_by_user, switched_off or forgotten is missing")


def group4(h):
    return " ".join(h[i:i + 4] for i in range(0, len(h), 4))


def check_fingerprint():
    """The fingerprint's vectors (docs/PROTOCOL.md section 13): SHA-256 of the raw key, 12 hex, groups of four."""
    doc = json.loads((ROOT / "protocol/fixtures/fingerprint.json").read_text(encoding="utf-8"))
    if len(doc["vectors"]) < 3:
        problems.append("fingerprint.json: fewer than 3 vectors")
    for v in doc["vectors"]:
        key = bytes.fromhex(v["key"])
        if len(key) != 65 or key[0] != 4:
            problems.append(f"fingerprint.json {v['name']!r}: not a 65-byte uncompressed point")
        digest = hashlib.sha256(key).hexdigest()
        if v["sha256"] != digest or v["display"] != group4(digest[:12]):
            problems.append(f"fingerprint.json {v['name']!r}: display is {group4(digest[:12])!r}, sha256 {digest}")
    text = (ROOT / "docs/PROTOCOL.md").read_text(encoding="utf-8")
    for phrase in ("**The fingerprint**", "first 12 lowercase hex characters", "It is a label, not an authenticator"):
        if phrase not in text:
            problems.append(f"docs/PROTOCOL.md: {phrase!r} is missing (the fingerprint's definition)")


def check_optins():
    """Every switch of Protocol.OPTINS is in the schema's OptIns, has its constant, its row in the app and its text."""
    java = ROOT / "android/app/src/main/java/io/github/c0decave/axross/companion"
    proto = (java / "protocol/Protocol.java").read_text(encoding="utf-8")
    block = proto[proto.index("OPTINS = "):]
    block = block[:block.index("));")]
    names = re.findall(r'"([a-z_]+)"', re.sub(r"//[^\n]*", "", block))
    optins = (java / "OptIns.java").read_text(encoding="utf-8")
    main = (java / "MainActivity.java").read_text(encoding="utf-8")
    props = SCHEMA["$defs"]["OptIns"]["properties"]
    strings = (ROOT / "android/app/src/main/res/values/strings.xml").read_text(encoding="utf-8")
    for n in names:
        const = re.search(r'static final String (\w+) = "' + n + '";', optins)
        if not const:
            problems.append(f"OptIns.java: no constant for the switch {n}")
            continue
        if f"switches.put(OptIns.{const.group(1)}," not in main:
            problems.append(f"MainActivity.java: the switch {n} is not registered (show_optin could not mark it)")
        if f"R.string.optin_{n}" not in main:
            problems.append(f"MainActivity.java: no text for the switch {n}")
        if n not in props:
            problems.append(f"schema: OptIns has no property {n}")
        if f'name="optin_{n}"' not in strings:
            problems.append(f"strings.xml: no optin_{n}")
    if "relay" not in names:
        problems.append("Protocol.OPTINS: no relay switch (buddy maps optin \"relay\" to it)")


def check_relay():
    doc = json.loads((ROOT / "protocol/fixtures/relay.json").read_text(encoding="utf-8"))
    for case in doc["frames"]:
        where = f"relay.json {case['name']!r}"
        f, err = relay_decode(bytes.fromhex(case["hex"]))
        if err:
            problems.append(f"{where}: refused ({err})")
            continue
        for key, want in case.items():
            if key in ("name", "hex"):
                continue
            if key == "data":
                got = f["data"].hex()
            elif key == "data_len":
                got = len(f["data"])
            elif key == "data_first":
                got = f["data"][:4].hex()
            elif key == "data_last":
                got = f["data"][-4:].hex()
            else:
                got = f.get(key)
            if got != want:
                problems.append(f"{where}: {key} is {got!r}, the fixture says {want!r}")
    for case in doc["errors"]:
        f, err = relay_decode(bytes.fromhex(case["hex"]))
        if not err:
            problems.append(f"relay.json {case['name']!r}: decodes, but the fixture says it is an error")
    check_scripts(doc)
    check_enable(doc)
    check_end_reasons(doc)
    lim = doc["limits"]
    if (lim["frame_max"] != 16384 or lim["max_streams"] != 4 or lim["ping_misses"] != 2
            or lim["frame_cost_min"] != FRAME_COST_MIN or lim["ended_streams_max"] != ENDED_STREAMS_MAX
            or lim["ended_frames_max"] != ENDED_FRAMES_MAX or lim["credit_batch_divisor"] != 4
            or lim["relay_sessions_per_computer"] != 2 or lim["ended_frames_scope"] != "per stream"):
        problems.append("relay.json: limits differ from the ones this check reads")
    text = (ROOT / "docs/PROTOCOL.md").read_text(encoding="utf-8")
    section = text[text.find("## 14."):] if "## 14." in text else ""
    if not section:
        problems.append("docs/PROTOCOL.md: no section 14 (the sealed adb relay)")
    for name in list(RELAY_TYPES.values()) + [c for c in RELAY_CODES] + ["relay.enable", "silence_ms", "frame_max"]:
        if name not in section:
            problems.append(f"docs/PROTOCOL.md section 14 does not name {name}")


def main():
    check_schema()
    check_relay()
    check_optins()
    check_fingerprint()
    check_frames()
    check_requests()
    check_sessions()
    check_doc()
    for p in problems:
        print(p)
    if problems:
        return 1
    print("protocol: the schema, the fixtures and docs/PROTOCOL.md agree")
    return 0


if __name__ == "__main__":
    sys.exit(main())
