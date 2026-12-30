"""Acceptance only, never merged. What each real keyboard declares, what it puts in the box, and whether Send is offered."""
import re, sys, time, traceback
from keys import Keys, PINYIN
from phone import APP, GBOARD, Phone
from world import World

out, work, lang = sys.argv[1:4]
p = Phone(out, lang); w = World(p, work); k = Keys(p)


def step(name, act):
    try:
        p.log(step=name, result=act())
    except Exception as error:
        p.log(step=name, failed=str(error)[:900]); traceback.print_exc()
    p.shot(name)


def state():
    screen = p.look()
    field, send = p.field(screen), p.find(p.word("conversation_send"), screen)
    return {"box": field and field.text, "send offered": send and send.target().enabled, **k.declared()}


def clear():
    for _ in range(3):
        field = p.field()
        if not field or not field.text or field.text.startswith(("Message Ada", "给")):
            return
        k.delete(min(len(field.text) + 2, 20))


step("install", lambda: (w.install(), w.trust(), p.start())[0])
step("organisation", w.sign_in_organisation)
step("ada", lambda: (p.press("Ada"), time.sleep(3), p.compose())[0].label)
step("versions", lambda: p.sh(f"dumpsys package {GBOARD} | grep versionName; getprop ro.build.version.release"))
step("english only, word being typed", lambda: (k.type("hello"), state())[-1])
step("english only, after a space", lambda: (k.type(" "), state())[-1])
step("clear", clear)
if k.sdk >= 29:
    step("add chinese", k.add_chinese)
    step("back in ada", lambda: (p.start(), time.sleep(2), p.compose(), p.keyboard())[-1])
    step("two languages, english word being typed", lambda: (k.type("hello"), state())[-1])
    step("clear 2", clear)
    step("globe", lambda: (k.globe(), state())[-1])
    step("pinyin being typed", lambda: (k.type("nihao"), state())[-1])
    step("pinyin chosen", lambda: (k.candidate(), state())[-1])
    step("clear 3", clear)
    step("race: globe, then pinyin at once", lambda: (k.globe(), k.type("hi "), k.quick_globe("nihao"), state())[-1])
    step("clear 4", clear)
    step("globe back", lambda: (k.globe(), k.type("hello"), state())[-1])
else:
    step("pinyin keyboard", lambda: (p.sh(f"ime enable {PINYIN}/.PinyinIME; ime set {PINYIN}/.PinyinIME"), time.sleep(3), p.wait("DENY", 6) and p.press("DENY"), time.sleep(1), p.texts())[-1])
    step("pinyin compose", lambda: (p.compose(), time.sleep(2), state(), p.keyboard())[-2:])
    step("pinyin being typed", lambda: (k.type("nihao"), state())[-1])
    step("pinyin chosen", lambda: (k.candidate(), state())[-1])
    step("clear 3", clear)
    step("english mode", lambda: (k.globe(), k.type("hello"), state())[-1])
    step("back to gboard", lambda: (p.sh(f"ime set {GBOARD}/com.android.inputmethod.latin.LatinIME"), time.sleep(3), p.compose(), k.type("hello"), state())[-1])
