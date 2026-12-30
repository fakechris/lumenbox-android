"""Acceptance only, never merged. Needs you against the badge over two installations, Back from everywhere, and every sign-out."""
import json, re, sys, time
from checks import Checks
from keys import Keys
from phone import APP, Phone
from world import Server, World

out, work, lang, *flags = sys.argv[1:]
p = Phone(out, lang); w = World(p, work); k = Keys(p); c = Checks(p, out)
W = p.word
CHATS, MATTERS, ME = W("shell_tab_conversations"), W("shell_tab_matters"), W("shell_tab_me")
CANCEL = W("pairing_cancel")


def tab(which):
    p.press(which, last=True); time.sleep(1.2)


def at_roster(screen=None):
    screen = screen if screen is not None else p.look()
    return p.find(W("roster_open_all_conversations"), screen) is not None and p.find(CHATS, screen) is not None


def home():
    for _ in range(6):
        if p.focus() != APP:
            p.start()
        screen = p.look()
        if at_roster(screen):
            return
        if p.find(CHATS, screen):
            tab(CHATS)
            if at_roster():
                return
        p.back()
    raise AssertionError(f"could not reach the first screen: {p.texts()[:20]}")


def waiting():
    """The number the first screen gives, whole or partial."""
    for key in ("inbox_box_title", "inbox_box_partial_title"):
        hit = p.find(W(key))
        if hit:
            return int(re.search(r"\d+", hit.text).group())
    return None


def wait_count(wanted, seconds=75):
    end = time.time() + seconds
    while time.time() < end:
        if waiting() == wanted:
            return round(seconds - (end - time.time()))
        time.sleep(2)
    return None


def scroll_to(what, tries=9):
    for _ in range(tries):
        hit = p.find(what)
        if hit and hit.box[3] < p.size[1] - 260:
            return hit
        p.scroll()
    raise AssertionError(f"not found by scrolling: {getattr(what, 'pattern', what)}")


def beside(label, what):
    """The button on the same row as a name."""
    screen = p.look()
    row = p.find(label, screen)
    hits = p.find(what, screen, every=True)
    if not row or not hits:
        raise AssertionError(f"no button beside {label}: {p.texts(screen)[-25:]}")
    return min(hits, key=lambda n: abs(n.centre[1] - row.centre[1]))


def switch_to(name):
    home()
    now = p.find(re.compile(rf"^{re.escape(name)}$"))
    p.press(re.compile(r"^▾$")); time.sleep(1)
    p.press(re.compile(rf"^{re.escape(name)} \(")); time.sleep(3)


def needs_you_page():
    tab(MATTERS)
    segment = p.find(W("shell_segment_needs_you"))
    if segment:
        p.tap(*segment.target().centre); time.sleep(1)
    listed, seen = [], None
    for _ in range(6):
        labels = p.texts()
        listed += [t for t in labels if t not in listed]
        if labels == seen:
            break
        seen = labels
        p.scroll()
    for _ in range(4):
        p.scroll(up=True)
    return listed


def arriving():
    c.check("Nothing waits at first, and the screen says so", waiting() == 0, p.texts()[:10])
    personal.prompt("Ask a separate question in this topic", "one")
    org.prompt("Ask a separate question in this topic", "two")
    org.prompt("Create one called OpsOne", "three")
    time.sleep(12)
    truth = len(personal.inbox()) + len(org.inbox())
    took = wait_count(truth)
    c.check("What arrives on both installations is counted on the first screen", took is not None, {"servers": truth, "screen": waiting(), "seconds": took})
    p.shot("three wait over two installations")
    p.log(badge=[n.label for n in p.look() if re.search(rf"\b{truth}\b", n.label)])  # read from the picture: the badge is not among the words a screen reader gets


def listed_everywhere():
    for name in (MAC, ORG):
        switch_to(name)
        listed = needs_you_page(); p.shot(f"Needs you from {'personal' if name == MAC else 'organisation'}")
        own, other = (personal, org) if name == MAC else (org, personal)
        elsewhere = MAC if name == ORG else ORG
        group = [t for t in listed if re.match(rf"^{re.escape(elsewhere)} · {len(other.inbox())}$", t)]
        c.check(f"From {'the personal' if name == MAC else 'the organisation'} side: the other installation's items stand in a group with its name and number", bool(group), listed)
        head = [t for t in listed if W("inbox_title").match(t)]
        c.check("... and this one's own number is right", any(str(len(own.inbox())) in t for t in head), head)
        for item in own.inbox() + other.inbox():
            words = "OpsOne" if item["kind"] == "approval" else item["title"].split(": ")[-1][:30]
            c.check(f"... and it lists: {words}", any(words in t for t in listed), None)


def open_elsewhere():
    switch_to(MAC)
    needs_you_page()
    head = scroll_to(re.compile(rf"^{re.escape(ORG)} · \d+$")); p.scroll(); time.sleep(1)
    screen = p.look(); head = p.find(re.compile(rf"^{re.escape(ORG)} · \d+$"), screen) or head
    row = min((n for n in screen if n.label and n.target().clickable and n.box[1] > head.box[1]), key=lambda n: n.box[1])
    p.log(opening=row.label); p.tap(*row.target().centre); time.sleep(5)
    p.shot("an item of the other installation, opened")
    screen = p.look()
    c.check("Opening an item that waits elsewhere goes to its installation", p.find(re.compile(rf"^{re.escape(ORG)}$"), screen) is not None, p.texts(screen)[:25])
    p.back()
    c.check("Back from it stays in the app", p.focus() == APP, p.texts()[:15])
    p.shot("Back from it")
    home()


def settled_elsewhere():
    before = waiting()
    question = [i for i in org.inbox() if i["kind"] == "question"][0]
    p.log(answered=org.v1("POST", f"/inbox/{question['id']}/answer", {"action": "answer", "text": "Europe"}))
    took = wait_count(before - 1)
    c.check("Settled on another device: the count goes down by itself", took is not None, {"before": before, "now": waiting(), "seconds": took})
    org.prompt("Ask a separate question in this topic", "four"); time.sleep(4)
    took = wait_count(before)
    c.check("One more arrives: the count goes up by itself", took is not None, {"now": waiting(), "seconds": took})


def offline():
    w.web.open("http://127.0.0.1:8444/down").read(); time.sleep(25)
    home(); p.shot("organisation cannot be reached, first screen")
    title = next((t for t in p.texts() if W("inbox_box_partial_title").match(t) or W("inbox_box_title").match(t)), None)
    listed = needs_you_page(); p.shot("organisation cannot be reached, Needs you")
    said = [t for t in listed if ORG in t]
    c.check("One installation out of reach: the app says so or still lists what it knew", bool(said) or (title and W("inbox_box_partial_title").match(title)), {"title": title, "listed": listed[:30]})
    w.web.open("http://127.0.0.1:8444/up").read()
    home()
    truth = len(personal.inbox()) + len(org.inbox())
    took = wait_count(truth, 120)
    c.check("Within reach again: everything is counted again", took is not None, {"servers": truth, "screen": waiting(), "seconds": took})


def answer_on_the_phone():
    switch_to(MAC)
    needs_you_page(); before = len(personal.inbox())
    p.log(card=p.texts())
    card = scroll_to(re.compile("Which region")); p.tap(*card.target().centre); time.sleep(3)
    p.shot("the question, opened")
    reply = p.field()
    p.tap(*reply.centre); time.sleep(2)
    if lang == "zh":
        k.globe()  # its keyboard opens in Pinyin
    k.type("Europe"); p.log(written=p.field().text)
    time.sleep(50)  # the app reads both installations again meanwhile, twice and more
    c.check("A half-written reply is still there after the installations were read again", p.field().text.strip() == "Europe", p.field().text)
    p.back(); time.sleep(1)
    p.shot("the reply, written"); buttons = p.find(W("conversation_send"), every=True); p.log(buttons=[(n.box, n.target().enabled) for n in buttons])
    p.tap(*[n for n in buttons if n.target().enabled][0].target().centre); time.sleep(6)
    c.check("A question answered on the phone is settled on the server", len(personal.inbox()) == before - 1, [i["title"] for i in personal.inbox()]); p.shot("answered on the phone")


def back_everywhere():
    def one(name, opening, back_to, times=1):
        home()
        try:
            opening(); time.sleep(1.5)
        except AssertionError as error:
            c.check(f"Back from {name}: the screen could be opened", False, str(error)[:300], gap=True)
            return
        p.shot("open " + name); there = p.texts()
        for _ in range(times):
            p.back()
        screen = p.look()
        c.check(f"Back from {name}", p.focus() == APP and back_to(screen), {"was": there[:9], "now": p.texts(screen)[:9]})

    me = lambda s: p.find(W("me_section_installations_title"), s) is not None or p.find(W("me_section_account_title"), s) is not None or p.find(W("me_section_troubleshooting_title"), s) is not None or p.find(W("me_section_devices_title"), s) is not None or (p.find(W("me_diagnosis_entry"), s) is not None and p.find(W("pairing_back"), s) is None)
    chat = lambda s: p.field(s) is not None
    switch_to(ORG)
    one("Me", lambda: tab(ME), at_roster)
    one("Matters, Needs you", lambda: tab(MATTERS), at_roster)
    for segment in ("shell_segment_tasks", "shell_segment_automations"):
        one(f"Matters, {segment[14:]}", lambda: (tab(MATTERS), p.press(W(segment))), at_roster)
    one("the notification check", lambda: (tab(ME), scroll_to(W("me_diagnosis_entry")), p.press(W("me_diagnosis_entry"))), me)
    one("the sign-out question", lambda: (tab(ME), scroll_to(W("me_org_sign_out")), p.press(W("me_org_sign_out"))), me)
    one("All conversations", lambda: p.press(W("roster_open_all_conversations")), at_roster)
    home(); p.press(W("roster_open_all_conversations")); time.sleep(1.5); p.press(W("conversation_back_to_list")); time.sleep(1)
    c.check("The arrow on All conversations goes back too", at_roster(), p.texts()[:9])
    one("the desktop", lambda: p.press(re.compile("^🖥$")), at_roster)
    one("a conversation", lambda: p.press("Ada"), at_roster)
    one("a conversation with the keyboard open", lambda: (p.press("Ada"), time.sleep(2), p.compose()), chat)
    one("a conversation with the keyboard open, twice", lambda: (p.press("Ada"), time.sleep(2), p.compose()), at_roster, times=2)
    one("a conversation's menu", lambda: (p.press("Ada"), time.sleep(2), p.press(W("conversation_actions"))), chat)
    one("the question history", lambda: (p.press("Ada"), time.sleep(2), p.press(W("conversation_questions"))), chat)
    one("the message tools", lambda: (p.press("Ada"), time.sleep(2), p.press(W("conversation_tools"))), chat)
    one("the installation list", lambda: p.press(re.compile("^▾$")), at_roster)
    one("pairing", lambda: (tab(ME), p.press(W("me_add_pair_paste"))), lambda s: p.find(ME, s) is not None)
    one("organisation sign-in", lambda: (tab(ME), p.press(W("me_add_organisation"))), lambda s: p.find(ME, s) is not None)
    home(); p.back()
    c.check("Back from the first screen leaves the app", p.focus() != APP, p.focus())
    p.start(); time.sleep(2)
    c.check("Coming back finds the first screen", at_roster(), p.texts()[:9])


def leaving():
    """Sign-outs and removals: Cancel changes nothing, confirming takes only the one that was named."""
    shown = w.ask(org.said["base"] + "/api/devices/pairing", {})
    code = re.search("code=([^&]+)", shown["link"]).group(1)
    p.log(tablet=org.v1("POST", "/auth/pair", {"code": code, "deviceName": "Tablet", "platform": "android"}).get("status"))
    all_devices = org.devices()
    c.check("Two devices are signed in to the organisation", len(all_devices) == 2, [n for _, n in all_devices])
    switch_to(ORG); tab(ME)
    remove, revoke, sign_out, confirm_out = W("shell_remove"), W("shell_device_revoke"), W("shell_device_sign_out_this_phone"), W("me_org_sign_out_confirm_yes")
    scroll_to(W("me_section_account_title")); time.sleep(1)
    if not p.find("Tablet"):
        refresh = p.find(re.compile("^(Refresh.*|刷新.*)$"))
        if refresh:
            p.tap(*refresh.target().centre); time.sleep(4)
    scroll_to("Tablet")
    p.tap(*beside("Tablet", revoke).target().centre); time.sleep(1.2); p.shot("remove Tablet?")
    c.check("Removing another device asks first and names it", p.find(W("me_device_remove_confirm_title", "Tablet")) is not None, p.texts())
    p.press(CANCEL); time.sleep(2)
    c.check("Cancel: both devices are still signed in", org.devices() == all_devices, [n for _, n in org.devices()])
    p.tap(*beside("Tablet", revoke).target().centre); time.sleep(1); p.back(); time.sleep(1.5)
    c.check("Back on the question: both devices are still signed in", org.devices() == all_devices, [n for _, n in org.devices()])
    p.tap(*beside("Tablet", revoke).target().centre); time.sleep(1)
    p.press(remove, last=True); time.sleep(4)
    left = org.devices()
    c.check("Confirm: only the tablet is gone", len(left) == 1 and left[0][1] != "Tablet", [n for _, n in left]); p.shot("the tablet is gone")
    # This phone, from the device list.
    screen = p.look(); buttons = p.find(sign_out, screen, every=True); p.log(sign_out_buttons=[n.box for n in buttons])
    p.tap(*buttons[0].target().centre); time.sleep(1.2); p.shot("sign this phone out?")
    c.check("Signing this phone out asks first and names the organisation", p.find(W("me_org_sign_out_confirm_title", ORG)) is not None, p.texts())
    p.press(CANCEL); time.sleep(2)
    c.check("Cancel: this phone is still signed in", org.devices() == left, [n for _, n in org.devices()])
    # The Mac, from the list of installations, while the organisation is open.
    for _ in range(7):
        p.scroll(up=True)
    p.tap(*beside(MAC, remove).target().centre); time.sleep(3); p.shot("unpair the Mac?")
    c.check("Removing the Mac asks first and names it", p.find(W("shell_unpair_title", MAC)) is not None, p.texts()[:14])
    p.press(CANCEL); time.sleep(1.5); home()
    p.press(re.compile("^▾$")); time.sleep(1); names = [t for t in p.texts() if "(" in t]; p.back()
    c.check("Cancel: both installations are still on the phone", any(MAC in t for t in names) and any(ORG in t for t in names), names)
    # Now the organisation, for good, from its account row.
    switch_to(ORG); tab(ME); scroll_to(W("me_section_account_title"))
    p.scroll(); time.sleep(1)
    p.press(W("me_org_sign_out"), last=True); time.sleep(1); p.shot("sign out for good?")
    p.press(confirm_out, last=True); time.sleep(6); p.shot("signed out of the organisation")
    screen = p.texts()
    c.check("Confirm: the organisation is gone and the Mac is still here", personal.devices() and not any(ORG in t for t in screen), {"screen": screen[:14], "organisation devices": [n for _, n in org.devices()]})
    home(); before = len(personal.heard())
    p.press("Ada"); time.sleep(3)
    c.check("... and the Mac still opens a conversation", p.field() is not None, p.texts()[:8])
    p.back(); p.back(); home()


w.install(); w.trust(); p.start()
w.pair_personal(); p.log(personal=w.confirm_personal())
w.sign_in_organisation()
personal, org = Server(w, "personal"), Server(w, "org")
ORG = w.host
names = p.texts()
p.press(re.compile("^▾$")); time.sleep(1); p.shot("installations")
MAC = next(re.sub(r" \(Mac\)$", "", t) for t in p.texts() if t.endswith("(Mac)")); p.back(); p.log(mac=MAC)
c.part("things arriving", arriving)
c.part("listed from both sides", listed_everywhere)
c.part("opening one that waits elsewhere", open_elsewhere)
c.part("settled and arriving", lambda: (home(), settled_elsewhere()))
c.part("one installation out of reach", offline)
c.part("the question on the phone", answer_on_the_phone)
c.part("Back", back_everywhere)
c.part("leaving", leaving)
sys.exit(c.finish())
