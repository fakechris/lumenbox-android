"""Acceptance only, never merged. Send, with real keyboards: what the person typed is what the server heard, once."""
import re, sys, time
from checks import Checks
from keys import Keys, PINYIN
from phone import GBOARD, Phone
from world import Server, World

out, work, lang, *flags = sys.argv[1:]
p = Phone(out, lang); w = World(p, work); k = Keys(p); c = Checks(p, out)
SEND, STOP = p.word("conversation_send"), p.word("conversation_stop")
LATIN = f"{GBOARD}/com.android.inputmethod.latin.LatinIME"
AOSP = "aosp" in flags


def box(screen=None):
    field = p.field(screen)
    text = field.text if field else None
    return "" if text is None or p.word("conversation_message_hint").match(text) else text


def offered(screen=None):
    send = p.find(SEND, screen)
    return bool(send and send.target().enabled)


def tap_send(times=1):
    send = p.find(SEND).target().centre
    p.sh("; ".join([f"input tap {send[0]} {send[1]}"] * times))
    p.log(tap="Send", times=times)
    time.sleep(1.2)


def heard_more(before, seconds=8):
    end = time.time() + seconds
    while time.time() < end and len(org.heard()) == before:
        time.sleep(0.5)
    time.sleep(1.5)  # long enough for a second copy to arrive too
    return org.heard()[before:]


def clear():
    for _ in range(4):
        if not box():
            return
        k.delete(min(len(box()) + 2, 25))


def write(words):
    """Types words on the English keyboard; a slow emulator can drop or hold a key, so it types them again if the box differs."""
    for _ in range(3):
        k.type(words)
        if box().strip() == words.strip():
            return
        p.log(mistyped=box()); clear()


PINYIN_TYPE = "617035939"  # what Gboard 14 and 15 call their own Pinyin keyboard


def on_pinyin():
    return p.sh("settings get secure selected_input_method_subtype").strip() == PINYIN_TYPE


def sent_as(name, words, before):
    got = heard_more(before)
    c.check(f"{name}: the server heard it once, as typed", [g.strip() for g in got] == [words], got)
    c.check(f"{name}: the box is empty afterwards", box() == "", box())


def last_word():
    before = len(org.heard())
    write("please check the report")
    screen = p.look()
    c.check("English: the box holds what was typed", box(screen) == "please check the report", box(screen))
    p.shot("English word still being typed")
    if not c.check("English: Send is offered without a space after the last word", offered(screen), k.declared(), gap=True):
        k.type(" ")
        c.check("English: Send is offered after a space", offered(), k.declared())
    tap_send()
    sent_as("English", "please check the report", before)
    write("thanks")
    c.check("English: nothing of the last message comes back with the next", box() == "thanks", box())
    if not offered():
        k.type(" ")
    before = len(org.heard())
    tap_send()
    sent_as("English, the next message", "thanks", before)


def double_tap():
    before = len(org.heard())
    write("only once ")
    tap_send(times=3)
    sent_as("Three quick taps on Send", "only once", before)


def while_working():
    before = len(org.heard())
    write("Write a very long summary ")
    tap_send()
    heard_more(before)
    time.sleep(2)
    stop = p.wait(STOP, 10)
    c.check("While an agent works: Stop is there", stop is not None, p.texts()[-12:])
    write("also this")
    c.check("While an agent works: the box takes words", box() == "also this", box())
    if not offered():
        k.type(" ")
    c.check("While an agent works: Send is offered", offered())
    p.shot("Send while an agent works")
    middle = len(org.heard())
    tap_send()
    sent_as("While an agent works", "also this", middle)
    c.check("While an agent works: sending did not stop the agent", p.find(STOP) is not None or stop is None, None)


def draft():
    clear()
    write("keep this ")
    p.back()
    c.check("Back with the keyboard open only puts the keyboard away", p.keyboard() is None and p.field() is not None, p.texts()[:6])
    p.back()
    c.check("Back again goes to the list", p.find(p.word("shell_tab_me")) is not None, p.texts()[:8])
    p.press("Ada"); time.sleep(2)
    c.check("The draft is still in the box", box().strip() == "keep this", box())
    p.compose(); clear()


def pinyin_on():
    if k.sdk < 29:
        p.sh(f"ime enable {PINYIN}/.PinyinIME; ime set {PINYIN}/.PinyinIME"); time.sleep(3)
        if p.wait("DENY", 5):
            p.press("DENY")
        time.sleep(1); p.compose(); time.sleep(2); p.tap(275, 1805); time.sleep(2)
        p.shot("Pinyin keyboard")
    else:
        k.globe()
        if k.sdk >= 35 and not on_pinyin():
            k.globe()


def pinyin_off():
    if k.sdk < 29:
        p.sh(f"ime set {LATIN}"); time.sleep(2); p.compose()
    else:
        k.globe()
        if k.sdk >= 35 and on_pinyin():
            k.globe()


def pinyin():
    if k.sdk >= 29:
        if lang == "en":
            p.log(languages=k.add_chinese())
        p.start(); time.sleep(2); p.compose(); time.sleep(1)
        pinyin_on()
        for _ in range(20):  # until the keyboard has fetched its Chinese words: before that its Pinyin keys type plain letters
            clear(); k.type("nihao"); k.candidate()
            if box() == "你好":
                break
            p.log(keyboard="has no Chinese words yet", box=box()); clear(); time.sleep(30)
        else:
            raise AssertionError("the keyboard never got its Chinese words")
        clear(); pinyin_off()
    pinyin_on(); clear()
    before = len(org.heard())
    k.type("nihao")
    screen = p.look(); p.shot("Pinyin being typed")
    c.check("Pinyin being typed: Send is not offered", not offered(screen), {"box": box(screen), **k.declared()})
    tap_send(times=2)
    c.check("Pinyin being typed: tapping Send sends nothing", heard_more(before, 4) == [], org.heard()[before:])
    k.candidate()
    c.check("Pinyin chosen: the characters are in the box", box() == "你好", box())
    c.check("Pinyin chosen: Send is offered", offered())
    tap_send()
    sent_as("Chinese", "你好", before)
    # Characters already chosen, then more pinyin not yet chosen.
    k.type("nihao"); k.candidate(); k.type("zaijian")
    before, held = len(org.heard()), box(); p.shot("Chosen characters, then pinyin")
    tap_send()
    got = heard_more(before, 5)
    c.check("Chosen characters, then unfinished pinyin: no pinyin reaches the server", not any(re.search("[a-z]", g) for g in got), {"box before": held, "heard": got, "box after": box()})
    k.candidate(); p.log(box=box())
    before = len(org.heard())
    if box() and offered():
        kept = box(); tap_send()
        sent_as("What was left", kept, before)
    clear()


def switching():
    pinyin_off(); clear()
    before = len(org.heard())
    write("hel")
    k.quick_globe("nihao") if k.sdk >= 29 else (pinyin_on(), k.type("nihao"))
    p.shot("Pinyin right after switching mid-word")
    held = box(); tap_send()
    got = heard_more(before, 5)
    c.check("Switched mid-word: no pinyin reaches the server", not any("ni" in g for g in got), {"box": held, "heard": got})
    if not got:
        k.candidate(); held = box(); before = len(org.heard())
        c.check("Switched mid-word: both parts are kept", held.startswith("hel") and re.search("[\u4e00-\u9fff]", held) is not None, held)
        tap_send(); sent_as("Switched mid-word", held.strip(), before)
    clear()
    # English through the Chinese keyboard: typed, then Enter, which keeps the letters as they are.
    before = len(org.heard())
    k.type("hello"); held = box(); at = k.lines()[1][3]
    p.tap(994, at); time.sleep(1)
    after = box(); p.shot("English through the Chinese keyboard")
    c.check("Chinese keyboard, English letters kept with Enter: they are in the box once", after.strip() == "hello", {"before": held, "after": after}, gap=True)
    if after.strip() == "hello":
        c.check("Chinese keyboard, English letters kept with Enter: Send is offered", offered(), k.declared(), gap=True)
        tap_send(); sent_as("English through the Chinese keyboard", "hello", before)
    clear(); pinyin_off(); clear()
    before = len(org.heard())
    write("back again ")
    tap_send(); sent_as("English again after Chinese", "back again", before)


w.install(); w.trust(); p.start()
w.sign_in_organisation()
org = Server(w, "org")
p.press("Ada"); time.sleep(3); p.compose(); time.sleep(2)
if lang == "zh" and k.sdk >= 35 and on_pinyin():
    k.globe()  # a phone in Chinese opens this keyboard in Pinyin, with English second
c.part("the last word", last_word)
c.part("three quick taps", double_tap)
c.part("while an agent works", while_working)
c.part("a draft", lambda: (p.compose(), draft()))
if not AOSP:
    c.part("Pinyin", pinyin)
    c.part("switching", switching)
p.log(heard=org.heard())
sys.exit(c.finish())
