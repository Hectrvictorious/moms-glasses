#!/usr/bin/env python3
"""Claude with Josh's Glasses' tools, asked the way Josh will ask through his glasses.

Visor's assistant sends each question to Claude with its own system prompt and tools, and the tools apps offer come
last, described as "[Josh's Glasses] ...". This builds the same request as Visor does (core/assistant Brain.kt: the
system prompt, remember, forget and end_conversation, then the app's tools; up to six rounds of tool calls; max_tokens
400 for the spoken answer plus 4,000 for thinking; Visor's default model, Claude Haiku 5.5) and runs each tool Claude
calls with the app's own code, at the desk (testphone/desk), on landing_check.py's made-up day and pretend relay, and
boat_world.py's pretend boat app. Nothing reaches The Landing or the boat app.

It checks that Claude picks the right tool for each request with the right words, that the change lands in The
Landing's copy, and that the answer is short and speakable (no lists or markdown), as the glasses will say it.

    ANTHROPIC_API_KEY=... python3 testphone/claude_check.py --landing ../the-landing \\
        --desk testphone/desk/build/install/desk/bin/desk --out testphone-out

Without ANTHROPIC_API_KEY it says so and stops, passing. A run is about thirty short requests: with Claude Haiku 5.5,
about a cent.
"""
import argparse, base64, datetime, json, os, re, subprocess, sys, tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from landing_check import ET, World, made_up_export, serve  # noqa: E402
from boat_world import Family, site  # noqa: E402

# As Visor's Brain.kt has them.
SYSTEM_PROMPT = (
    "You are the voice assistant in a pair of Meta smart glasses, run by the wearer's own app, Visor. "
    "Everything you write is spoken aloud through the glasses' speakers, so answer in one to three short, "
    "natural sentences unless asked for more. No lists, markdown, emoji, URLs or citations. "
    "Reply in the language the wearer speaks. When an image is attached, it is what the wearer is looking at "
    "through the glasses' camera right now."
)
END_PROMPT = (" After each answer the glasses keep listening. When the wearer thanks you, says goodbye, "
              "says they need nothing more or turns down what you offered, call end_conversation and answer in a few words.")
VISOR_TOOLS = [
    {"name": "remember", "description": "Keep a lasting fact about the wearer for later conversations.",
     "input_schema": {"type": "object", "properties": {"fact": {"type": "string", "description": "One short sentence addressed to the wearer, in their language, e.g. \"Your sister is called Giulia.\""}}, "required": ["fact"]}},
    {"name": "forget", "description": "Drop a fact you remember that is wrong or outdated, or that the wearer asks you to forget.",
     "input_schema": {"type": "object", "properties": {"id": {"type": "string", "description": "The fact's id."}}, "required": ["id"]}},
    {"name": "end_conversation", "description": "After each answer the glasses keep listening for another question. Call this when the wearer is "
     "done: they say no, that's all, thanks, stop or goodbye, or they turn down what you offered. The glasses then "
     "stop listening after this answer. Still answer, in a few words.", "input_schema": {"type": "object", "properties": {}}},
]
GLASSES_TOKENS, THINKING_TOKENS, MAX_TOOL_ROUNDS = 400, 4000, 6
APP_LABEL = "Josh's Glasses"
PRICES = {"claude-haiku-5-5": (0.10, 0.50), "claude-sonnet-5-5": (2.0, 10.0), "claude-opus-5-5": (4.0, 20.0)}

FAILS = []


def check(ok, what, detail=""):
    print(("ok    " if ok else "FAIL  ") + what + (f"  ({detail})" if detail and not ok else ""), flush=True)
    if not ok:
        FAILS.append(what)
    return ok


def speakable(text):
    """What the glasses can say as it is: short, with no markdown, list or link."""
    return bool(text.strip()) and len(text) <= 600 and not re.search(r"(^|\n)\s*([-*•]|\d+\.)\s|[#*_`]|https?://", text)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--landing", required=True, help="a checkout of The Landing's repository")
    ap.add_argument("--desk", required=True, help="testphone/desk, built with installDist")
    ap.add_argument("--out", default="testphone-out")
    ap.add_argument("--model", default=os.environ.get("CLAUDE_MODEL", "claude-haiku-5-5"), help="Visor's default unless set")
    a = ap.parse_args()
    if not os.environ.get("ANTHROPIC_API_KEY"):
        print("No ANTHROPIC_API_KEY: the real Claude check is skipped. Add it as a repository secret to run it.")
        return 0
    import anthropic  # only needed with a key

    landing, desk_bin, out = Path(a.landing).resolve(), Path(a.desk).resolve(), Path(a.out).resolve()
    out.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="claude-check-"))
    export, sim, sermons, ddir = (work / n for n in ("export", "sim", "sermons", "desk"))
    for p in (sim, sermons, ddir):
        p.mkdir()
    today = datetime.datetime.now(ET).date().isoformat()
    made_up_export(str(export), today)
    (sermons / "m1700000000000.txt").write_text(
        "The Neighbor on the Road\n\nA made-up manuscript for the test. Who is my neighbor, he asked.\n\nThe one who showed mercy.\n")
    key = base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip("=")
    keyf = work / "key.txt"
    keyf.write_text(key)
    world = World(str(landing / "site"), str(sim))
    httpd, base = serve(world)
    # The boat app, now: the made-up forecast and 511 notice, and the boat on the run from the family's saved messages.
    fam = Family()
    now = datetime.datetime.now(ET)
    ms = int(now.timestamp() * 1000)
    site(str(sim / "boat"), now, fam, [fam.seal("b", {"boat": "henrylee", "src": "auto", "at": ms}, ms)])
    famf = work / "family.txt"
    famf.write_text(fam.link)

    def desk(*args):
        r = subprocess.run([str(desk_bin), "--dir", str(ddir), "--key-file", str(keyf), "--edition", base + "edition.json",
                            "--relay", base + "relay/", "--archive", base + "site/data/sync.json", "--sermons", str(sermons),
                            "--boat-site", base + "sim/boat/", "--boat-relay", base + "relay/sibclaude", "--boat-key-file", str(famf), *args],
                           capture_output=True, text=True, timeout=180)
        if r.returncode != 0:
            raise SystemExit(f"the desk failed on {args[0]}: {r.stderr.strip()[-800:]}")
        return json.loads(r.stdout.strip().splitlines()[-1])

    r = subprocess.run([sys.executable, str(landing / "tools" / "landing_sync.py"), "publish", "--export", str(export), "--key-file", str(keyf),
                        "--out", str(work / "edition"), "--relay", base + "relay/", "--site", base + "site/", "--via", "relay"],
                       capture_output=True, text=True, timeout=600)
    world.edition = (work / "edition" / "edition.json").read_bytes()
    check(desk("sync")["today"] is not None, "the desk has the made-up day")

    specs = desk("specs")
    app_tools = {s["name"] for s in specs}
    # As Visor offers an app's tools: last, its name in brackets before the description.
    tools = VISOR_TOOLS + [{"name": s["name"], "description": f"[{APP_LABEL}] {s['description']}", "input_schema": s["schema"]} for s in specs]
    client = anthropic.Anthropic()
    used = {"in": 0, "out": 0}
    transcript = []

    def ask(question):
        """One question as Visor asks it; returns what the glasses would say and the tools called, in order."""
        now = datetime.datetime.now(ET)
        system = (SYSTEM_PROMPT + f" It is {now.strftime('%A')} {now.day} {now.strftime('%B %Y, %H:%M')}." +
                  " The glasses are set to English." + END_PROMPT)
        messages = [{"role": "user", "content": [{"type": "text", "text": question}]}]
        calls, said = [], ""
        transcript.append(f"Josh: {question}")
        for _ in range(MAX_TOOL_ROUNDS):
            resp = client.messages.create(model=a.model, max_tokens=GLASSES_TOKENS + THINKING_TOKENS, system=system,
                                          messages=messages, tools=tools)
            used["in"] += resp.usage.input_tokens
            used["out"] += resp.usage.output_tokens
            if resp.stop_reason == "refusal":
                transcript.append("  (Claude declined)")
                return "", calls
            text = "".join(b.text for b in resp.content if b.type == "text")
            if text.strip():
                said = text
            uses = [b for b in resp.content if b.type == "tool_use"]
            if resp.stop_reason != "tool_use" or not uses:
                break
            messages.append({"role": "assistant", "content": resp.content})
            results = []
            for u in uses:
                calls.append((u.name, dict(u.input)))
                if u.name in app_tools:
                    reply = desk("tool", u.name, json.dumps(u.input))
                    text_out, error = reply["text"], reply["error"]
                else:
                    text_out, error = "Done.", False
                transcript.append(f"  tool {u.name} {json.dumps(u.input)} -> {'error: ' if error else ''}{text_out}")
                result = {"type": "tool_result", "tool_use_id": u.id, "content": text_out}
                if error:
                    result["is_error"] = True
                results.append(result)
            messages.append({"role": "user", "content": results})
        transcript.append(f"Glasses: {said}")
        print(f"    Josh: {question}\n    tools: {[c[0] for c in calls]}\n    glasses: {said}", flush=True)
        return said, calls

    def item(key_):
        t = desk("today")
        return next((i for i in t["items"] + t["reminders"] if i["key"] == key_), None)

    def first(calls, name):
        return next((args for n, args in calls if n == name), None)

    said, calls = ask("What's next on my list today?")
    check(first(calls, "landing_today") is not None, "\"what's next\" reads today's list", str(calls))
    check(speakable(said), "and the answer is short and speakable", said)

    said, calls = ask("Check off walking the dog.")
    args = first(calls, "landing_check_off") or {}
    check(re.search(r"walk|dog", args.get("item", ""), re.I) and not args.get("undo"), "\"check off walking the dog\" calls check off with the walk", str(calls))
    check(item("i/t2") and item("i/t2")["done"], "and the walk is checked off in The Landing's copy")
    check(speakable(said) and re.search(r"walk|dog", said, re.I), "and the answer says so", said)

    said, calls = ask("I called the plumbing supply, mark that one done.")
    args = first(calls, "landing_check_off") or {}
    check(re.search(r"plumb", args.get("item", ""), re.I), "a reminder in other words: the plumbing call", str(calls))
    check(item("r/R1") and item("r/R1")["done"], "and the reminder is done in The Landing's copy")

    said, calls = ask("Oops, I haven't actually walked the dog yet. Put it back on my list.")
    args = first(calls, "landing_check_off") or {}
    check(args.get("undo") is True and re.search(r"walk|dog", args.get("item", ""), re.I), "\"put it back\" calls check off with undo", str(calls))
    check(item("i/t2") and not item("i/t2")["done"], "and the walk is back on the list")

    said, calls = ask("Add call Sam about the youth retreat to The Landing.")
    args = first(calls, "landing_add") or {}
    check(re.search(r"sam", args.get("text", ""), re.I) and re.search(r"retreat", args.get("text", ""), re.I), "\"add ... to The Landing\" sends it in his words", str(calls))
    check(speakable(said), "and the answer is speakable", said)

    said, calls = ask("Put my sermon about the neighbor on the display so I can rehearse it.")
    check(first(calls, "sermon_show") is not None, "\"put my sermon on the display\" shows it on the teleprompter", str(calls))
    check((ddir / "prompter.txt").exists() and (ddir / "prompter.txt").read_text().startswith("The Neighbor on the Road"), "and the teleprompter has it")

    said, calls = ask("Okay, take the sermon off the display.")
    check(first(calls, "sermon_close") is not None, "\"take it off\" closes the teleprompter", str(calls))

    said, calls = ask("Show my Landing list on my glasses.")
    check(first(calls, "landing_show") is not None, "\"show my Landing list\" opens it in its own window", str(calls))
    check((ddir / "window.txt").exists(), "and the window has it")

    said, calls = ask("Take my list off the display.")
    check(first(calls, "landing_close") is not None, "\"take my list off\" closes it", str(calls))
    check(not (ddir / "window.txt").exists(), "and the window is gone")

    said, calls = ask("When's the next boat to Swan's Island?")
    check(first(calls, "boat_times") is not None, "\"when's the next boat\" reads the boat app", str(calls))
    check(speakable(said) and re.search(r"\d|o'clock|noon|tomorrow", said, re.I), "and the answer says when, speakably", said)

    said, calls = ask("Show the boat on my glasses.")
    check(first(calls, "boat_show") is not None, "\"show the boat\" opens it in its own window", str(calls))
    check((ddir / "boat.txt").exists(), "and the window has it")

    said, calls = ask("Take the boat off my glasses.")
    check(first(calls, "boat_close") is not None, "\"take the boat off\" closes it", str(calls))
    check(not (ddir / "boat.txt").exists(), "and the window is gone")

    words = ddir / "screen.txt"
    said, calls = ask("Spell out To: My Love in Spanish on my screen.")
    check(first(calls, "text_show") is not None, "\"spell out ... on my screen\" puts the words on the Display", str(calls))
    check(words.exists() and re.search(r"mi amor", words.read_text(), re.I), "and the Display has them in Spanish", words.read_text() if words.exists() else "")
    check(speakable(said) and not re.search(r"can't|cannot|unable", said, re.I), "and Claude doesn't say it can't", said)

    said, calls = ask("How do you spell necessary?")
    check(first(calls, "text_show") is not None, "\"how do you spell\" shows the word", str(calls))

    said, calls = ask("Clear those words off my display.")
    check(first(calls, "screen_clear") is not None and not words.exists(), "\"clear those words\" takes them off", str(calls))

    said, calls = ask("Show me what an Atlantic puffin looks like.")
    args = first(calls, "picture_show") or {}
    check(re.search(r"puffin", args.get("search", ""), re.I), "\"show me what ... looks like\" looks for a picture", str(calls))
    check(speakable(said), "and the answer is speakable", said)

    said, calls = ask("What's the capital of Maine?")
    check(not any(n in app_tools for n, _ in calls) and re.search(r"augusta", said, re.I), "an ordinary question leaves The Landing alone", str(calls))

    said, calls = ask("Thanks, that's all.")
    check(not any(n in app_tools for n, _ in calls), "\"that's all\" calls none of The Landing's tools", str(calls))

    httpd.shutdown()
    cost_in, cost_out = PRICES.get(a.model, (0, 0))
    cost = used["in"] / 1e6 * cost_in + used["out"] / 1e6 * cost_out
    summary = f"{a.model}: {used['in']:,} tokens in, {used['out']:,} out" + (f", about ${cost:.4f}" if cost else "")
    print(summary)
    (out / "claude-check.txt").write_text("\n".join(transcript) + "\n\n" + summary + "\n")
    print("all checks passed" if not FAILS else f"{len(FAILS)} failed: " + "; ".join(FAILS))
    return 1 if FAILS else 0


if __name__ == "__main__":
    sys.exit(main())
