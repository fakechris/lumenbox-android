"""Acceptance only, never merged. The QR scanners: Back from them stays in the app. Apart, because the camera stops the Android 9 emulator itself."""
import re, sys, time
from checks import Checks
from phone import APP, Phone
from world import World

out, work, lang = sys.argv[1:4]
p = Phone(out, lang); w = World(p, work); c = Checks(p, out)
W = p.word
w.install(); w.trust(); p.sh(f"pm grant {APP} android.permission.CAMERA"); p.start(); time.sleep(2)
w.sign_in_organisation()
ME = W("shell_tab_me")


def scanner(name, entry):
    p.press(ME, last=True); time.sleep(1.5)
    p.press(W("me_add_pair_scan") if entry == "pair" else W("me_add_organisation")); time.sleep(2)
    if entry != "pair":
        p.press(re.compile("^(Scan organisation server QR|扫描组织服务器二维码)$"))
    time.sleep(8); p.shot("open " + name); p.log(on_screen=p.texts())
    for press in range(1, 5):
        p.back(); time.sleep(1); screen = p.look(); p.log(after_back=press, screen=p.texts(screen)[:10], app=p.focus())
        c.check(f"{name}, Back {press}: still in the app", p.focus() == APP, p.texts(screen)[:10])
        if p.find(ME, screen):
            break
    c.check(f"{name}: Back leads to the tabs", p.find(ME) is not None, p.texts()[:10])


c.part("the pairing scanner", lambda: scanner("the pairing scanner", "pair"))
c.part("the organisation scanner", lambda: scanner("the organisation scanner", "org"))
sys.exit(c.finish())
