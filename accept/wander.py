"""Acceptance only, never merged. A seeded random walk: presses anything a person could press, and checks after every step what must always hold."""
import re, sys, time
from checks import Checks
from phone import APP, Phone
from world import Server, World

out, work, lang, seed, steps = sys.argv[1:]
p = Phone(out, lang); w = World(p, work); c = Checks(p, out)
W = p.word
s = int(seed)


def rnd(n):
    global s
    s = (1664525 * s + 1013904223) & 0xFFFFFFFF
    return (s >> 8) % n


# Pressed only by hand, in places.py: these end the walk by leaving an installation or the language it reads.
LEAVE = [W(k) for k in ("me_org_sign_out", "shell_unpair_personal_mac_button", "shell_device_sign_out_this_phone", "me_org_sign_out_confirm_yes", "shell_remove")]
SKIP = LEAVE + [re.compile("^(English|简体中文|中文|Chinese)$")]
SEND, CHATS, MATTERS, ME = W("conversation_send"), W("shell_tab_conversations"), W("shell_tab_matters"), W("shell_tab_me")
faults, said, tally = [], [], {}


def fault(name, seen):
    faults.append(name); c.check(name, False, seen); p.shot("fault " + name)


def at_roster(screen):
    """The first screen, also where a phone on its side shows only its top."""
    top = [W("roster_open_all_conversations"), W("inbox_box_title"), W("inbox_box_partial_title")]
    return p.find(CHATS, screen) is not None and any(p.find(t, screen) for t in top)


def crashed():
    return re.findall(r"FATAL EXCEPTION.*\n.*Process: " + re.escape(APP), p.adb("logcat", "-d", "-b", "crash"))


def box(screen):
    field = p.field(screen)
    text = field.text if field else ""
    return "" if W("conversation_message_hint").match(text) else text


def count_right(when):
    """Every so often: go to the first screen by hand and compare its number with the servers."""
    for _ in range(9):
        if p.focus() != APP:
            p.start()
        screen = p.look()
        if at_roster(screen):
            break
        tab = p.find(CHATS, screen)
        p.tap(*tab.target().centre) if tab else p.back()
        time.sleep(1)
    else:
        return fault("the first screen can be reached", p.texts()[:20])
    end = time.time() + 75
    while True:
        truth = len(personal.inbox()) + len(org.inbox())
        hit = next((n.text for n in p.look() if W("inbox_box_title").match(n.text) or W("inbox_box_partial_title").match(n.text)), "")
        shown = int((re.findall(r"\d+", hit) or ["-1"])[0])
        if shown == truth or time.time() > end:
            break
        time.sleep(3)
    p.log(count=shown, servers=truth, when=when)
    if shown != truth:
        fault("the number on the first screen is what the servers hold", {"screen": hit, "servers": truth, "when": when})


w.install(); w.trust(); p.start()
w.pair_personal(); w.confirm_personal(); w.sign_in_organisation()
personal, org = Server(w, "personal"), Server(w, "org")
for n, server in enumerate((personal, org)):
    server.prompt("Ask a separate question in this topic", f"seed{n}"); server.prompt("Write the release notes and show me first", f"seedr{n}")
heard0 = {id(personal): len(personal.heard()), id(org): len(org.heard())}
asked = 0
time.sleep(5)
for step in range(1, int(steps) + 1):
    if p.adb("get-state").strip() != "device":
        fault("the emulator is still there", {"step": step}); break
    screen = p.look()
    here = "first" if at_roster(screen) else "inner"
    dice = rnd(100)
    fields = [n for n in screen if "EditText" in n.cls and n.pkg == APP]
    if dice < 20:
        act = "back"; p.back(); time.sleep(0.7)
        after = p.focus()
        if after != APP:
            popup = p.find(re.compile(r" \((Mac|.*)\)$"), screen) is not None and here == "first"
            if here != "first":
                fault("Back from an inner screen stays in the app", {"step": step, "was": p.texts(screen)[:25], "went to": after})
            p.start()
    elif dice < 30 and fields:
        field = fields[rnd(len(fields))]; words = f"walk {step}"
        act = "type"; p.tap(*field.centre); time.sleep(0.7)
        p.sh(f"input text '{words.replace(' ', '%s')}%s'"); time.sleep(0.5)
    elif dice < 40 and p.find(SEND, screen) and p.find(SEND, screen).target().enabled:
        act = "send"; said.append(box(screen).strip()); p.log(sending=said[-1])
        p.tap(*p.find(SEND, screen).target().centre); time.sleep(1.5)
    elif dice < 46:
        act = "turn"; p.sh(f"settings put system accelerometer_rotation 0; settings put system user_rotation {rnd(2)}"); time.sleep(1.5)
    elif dice < 50:
        act = "leave and return"; p.sh("input keyevent 3"); time.sleep(1.5); p.start()
    elif dice < 55:
        act = "scroll"; p.scroll(up=rnd(2) == 1)
    elif dice < 59 and asked < 8:
        act = "arrive"; asked += 1; (personal, org)[rnd(2)].prompt("Ask a separate question in this topic", f"w{step}")
    elif dice < 66:
        act = "tab"; tab = p.find((CHATS, MATTERS, ME)[rnd(3)], screen, last=True)
        if tab:
            p.tap(*tab.target().centre); time.sleep(0.8)
    else:
        act = "tap"
        can, seen = [], set()
        for n in screen:
            t = n.target() if n.label else n
            if n.pkg != APP or not (t.clickable and t.enabled) or t.box in seen:
                continue
            if any(rule.match(n.label) for rule in SKIP) or SEND.match(n.label):
                continue
            seen.add(t.box); can.append((n.label, t))
        if can:
            label, target = can[rnd(len(can))]
            inside = [n.label for n in screen if n.label and n.box[0] >= target.box[0] and n.box[1] >= target.box[1] and n.box[2] <= target.box[2] and n.box[3] <= target.box[3]]
            label = label or " / ".join(inside)
            p.log(step=step, tap=label[:60]); p.tap(*target.centre); time.sleep(1.2)
            if p.focus() != APP:
                p.log(outside=p.focus(), after=label[:60])
                for _ in range(3):
                    p.back()
                    if p.focus() == APP:
                        break
                else:
                    p.start()
    tally[act] = tally.get(act, 0) + 1
    p.log(step=step, act=act, here=here)
    if crashed():
        fault("the app does not crash", crashed()); p.adb("logcat", "-b", "crash", "-c"); p.start()
    if step % 40 == 0:
        p.sh("settings put system user_rotation 0"); time.sleep(1); count_right(step)
p.sh("settings put system user_rotation 0"); time.sleep(2); count_right("end")
time.sleep(5)
heard = personal.heard()[heard0[id(personal)]:] + org.heard()[heard0[id(org)]:]
walked = sorted(h.strip() for h in heard if h.strip().startswith("walk") or h.strip() in said)
p.log(said=said, heard=heard)
c.check("Everything sent on the phone was heard once, as it stood in the box", sorted(x for x in said if x) == walked, {"said": sorted(said), "heard": walked})
for name in ("Back from an inner screen stays in the app", "the number on the first screen is what the servers hold", "the app does not crash", "the first screen can be reached"):
    if name not in faults:
        c.check(name + f" ({steps} steps)", True, tally)
p.shot("end of the walk")
sys.exit(c.finish())
