"""Acceptance only, never merged. First look: which keyboards the image has, and whether the app reaches both servers."""
import json, sys, time, traceback, urllib.request
from phone import APP, GBOARD, Phone
from world import World

out, work, lang = sys.argv[1:4]
p = Phone(out, lang)


def step(name, act):
    try:
        p.log(step=name, result=act())
    except Exception as error:
        p.log(step=name, failed=str(error)[:900])
        traceback.print_exc()
    p.shot(name)


step("image", lambda: p.sh("getprop ro.build.fingerprint; ime list -a -s; pm list packages | grep -iE 'inputmethod|chrome|webview|latin'; wm size; wm density"))
w = World(p, work)
step("app", lambda: (w.install(), p.start(), p.texts())[-1])
step("ca", w.trust)
step("pair personal", w.pair_personal)
step("sign in organisation", w.sign_in_organisation)
step("screen", p.texts)
step("ime settings", lambda: (p.sh("am start -a android.settings.INPUT_METHOD_SETTINGS"), time.sleep(3), p.texts())[-1])
step("gboard activities", lambda: p.sh(f"dumpsys package {GBOARD} | grep -iE 'settings|versionName|locale' | head -40"))
step("gboard settings", lambda: (p.sh(f"am start -n {GBOARD}/com.google.android.apps.inputmethod.latin.preference.SettingsActivity"), time.sleep(3), p.texts())[-1])
step("gboard languages", lambda: (p.press("Languages" if lang == "en" else "语言", 8), time.sleep(2), p.texts())[-1])
step("gboard add", lambda: (p.press("ADD KEYBOARD", 5), time.sleep(3), p.texts())[-1])
step("subtypes", lambda: p.sh("dumpsys input_method | grep -iE 'subtype|mCurMethodId|mInputShown' | head -60"))
