"""Acceptance only, never merged. Typing on the keyboards the way a thumb does: taps on the keys, by where they are drawn."""
import re, time
from phone import GBOARD

ROWS = {"qwertyuiop": (59, 0), "asdfghjkl": (112, 1), "zxcvbnm": (218, 2)}
PINYIN = "com.google.android.inputmethod.pinyin"


class Keys:
    def __init__(self, phone):
        self.p = phone
        self.sdk = int(phone.sh("getprop ro.build.version.sdk"))

    def lines(self):
        """The y of the strip above the keys and of the four rows, from where the keyboard stands now."""
        box = self.p.keyboard()
        if not box:
            raise AssertionError("the keyboard is away")
        l, t, r, b = box
        if self.sdk >= 29:
            t = max(t, b - 883)  # a notice of the keyboard's own can stand above its strip
        self.top = t
        return t + 58, [t + 199, t + 353, t + 507, t + 661]

    def key(self, letter):
        strip, rows = self.lines_now
        if letter == " ":
            return 594, rows[3]
        if letter in ",.":
            return (218 if letter == "," else 858), rows[3]
        for row, (x, index) in ROWS.items():
            if letter in row:
                return x + round(107 * row.index(letter)), rows[index]
        raise KeyError(letter)

    def type(self, words, pause=0.0):
        self.lines_now = self.lines()
        taps = []
        for c in words:
            if c.isupper():
                taps.append((84, self.lines_now[1][2]))  # shift
            taps.append(self.key(c.lower()))
        self.p.sh("; ".join(f"input tap {x} {y}" + (f"; sleep {pause}" if pause else "") for x, y in taps), timeout=120)
        self.p.log(typed=words)
        time.sleep(0.7)

    def globe(self):
        self.lines_now = self.lines()
        self.p.tap(325, self.lines_now[1][3])
        time.sleep(1.5)

    def quick_globe(self, words):
        """Changes the keyboard's language and types on without waiting, as a quick thumb does."""
        self.lines_now = self.lines()
        taps = [(325, self.lines_now[1][3])] + [self.key(c) for c in words]
        self.p.sh("; ".join(f"input tap {x} {y}" for x, y in taps), timeout=120)
        self.p.log(quick=words)
        time.sleep(0.7)

    def candidate(self, index=0):
        self.lines_now = self.lines()
        self.p.tap(120 + 200 * index, self.lines_now[0])
        time.sleep(0.8)

    def delete(self, times=1):
        self.lines_now = self.lines()
        x, y = 992, self.lines_now[1][2]
        self.p.sh("; ".join([f"input tap {x} {y}"] * times), timeout=120)
        time.sleep(0.4)

    def add_chinese(self):
        """Adds Gboard's own Simplified Chinese (Pinyin) keyboard beside English, in Gboard's settings."""
        p = self.p
        p.sh(f"am start -n {GBOARD}/com.google.android.apps.inputmethod.latin.preference.SettingsActivity"); time.sleep(3)
        p.press(re.compile("^(Languages|语言)$")); time.sleep(1)
        p.press(re.compile("^(ADD KEYBOARD|Add keyboard|添加键盘)$", re.I)); time.sleep(2)
        p.press(re.compile("^(Search for a language|Search language|Search|搜索.*)$")); time.sleep(1)
        p.sh("input text Chinese"); time.sleep(2)
        p.press(re.compile(r"^(Chinese \(Simplified.*|中文（简体.*|简体中文.*)$")); time.sleep(4)
        p.shot("chinese keyboard choices")
        p.press(re.compile("^(done|完成)$", re.I)); time.sleep(10)
        said = p.texts(); p.shot("keyboard languages")
        return said

    def declared(self):
        p = self.p
        probe = p.adb("logcat", "-d", "-s", "accept-keyboard:I").strip().splitlines()
        return {"ime": p.sh("settings get secure default_input_method").strip(), "subtype": p.sh("settings get secure selected_input_method_subtype").strip(),
                "seen by the app": [line.split("accept-keyboard:")[-1].strip() for line in probe if "accept-keyboard" in line][-1:]}
