"""Acceptance only, never merged. Second look: both installations in, the keyboards on the screen."""
import re, sys, time, traceback
from phone import APP, GBOARD, Phone
from world import World

out, work, lang = sys.argv[1:4]
p = Phone(out, lang)
w = World(p, work)


def step(name, act):
    try:
        p.log(step=name, result=act())
    except Exception as error:
        p.log(step=name, failed=str(error)[:900]); traceback.print_exc()
    p.shot(name)


def subtype():
    return p.sh("dumpsys input_method | grep -iE 'mCurMethodId|mCurrentSubtype|mInputShown|mCurrentInputMethodSubtype'")


step("install", lambda: (w.install(), w.trust(), p.start())[0])
step("personal", w.pair_personal)
step("personal in", w.confirm_personal)
step("organisation", w.sign_in_organisation)
sdk = int(p.sh("getprop ro.build.version.sdk"))
if sdk >= 33:
    step("gboard settings", lambda: (p.sh(f"am start -n {GBOARD}/com.google.android.apps.inputmethod.latin.preference.SettingsActivity"), time.sleep(3))[-1])
    step("add", lambda: (p.press("Languages"), time.sleep(1), p.press("ADD KEYBOARD"), time.sleep(2), p.press("Search for a language"), time.sleep(1), p.sh("input text Chinese"), time.sleep(2), p.texts())[-1])
    step("chinese", lambda: (p.press(re.compile(r"^Chinese \(Simplified")), time.sleep(4), p.texts())[-1])
    step("done", lambda: (p.press("DONE"), time.sleep(8), p.texts())[-1])
else:
    step("pinyin", lambda: p.sh("ime enable com.google.android.inputmethod.pinyin/.PinyinIME; ime list -s; dumpsys input_method | grep -A60 'Input Methods:' | head -120"))
step("back in the app", lambda: (p.start(), time.sleep(2), p.texts())[-1])
step("ada", lambda: (p.press("Ada"), time.sleep(3), p.texts())[-1])
step("composer", lambda: (p.compose(), time.sleep(2), p.keyboard(), subtype())[-2:])
step("composer nodes", lambda: [(n.cls, n.label, n.box, n.enabled) for n in p.look() if n.label or "Edit" in n.cls])
if sdk >= 33:
    step("switch", lambda: (p.sh("input keyevent 204"), time.sleep(3), subtype(), p.keyboard())[-2:])
    for x in (150, 210, 260):
        step(f"globe {x}", lambda: (p.tap(x, 2130), time.sleep(2), subtype())[-1])
else:
    step("set pinyin", lambda: (p.sh("ime set com.google.android.inputmethod.pinyin/.PinyinIME"), time.sleep(3), p.compose(), time.sleep(3), subtype(), p.keyboard(), p.focus())[-3:])
step("type nihao by keys", lambda: (p.sh("input text nihao"), time.sleep(2), [(n.cls, n.label, n.box, n.enabled) for n in p.look() if n.label or "Edit" in n.cls])[-1])
