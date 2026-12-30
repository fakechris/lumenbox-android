"""Acceptance only, never merged. A phone driven the way a person does: what is on the screen, taps, the keyboard, Back."""
import json, os, re, subprocess, time, glob
import xml.etree.ElementTree as ET

APP = "com.lumenopen.lumenbox"
GBOARD = "com.google.android.inputmethod.latin"


def run(*args, timeout=60, check=False, binary=False):
    done = subprocess.run(args, capture_output=True, timeout=timeout)
    if check and done.returncode != 0:
        raise RuntimeError(f"{args}: {done.stderr.decode(errors='replace')[:400]}")
    return done.stdout if binary else done.stdout.decode(errors="replace")


class Node:
    def __init__(self, element, parents):
        a = element.attrib
        self.text, self.desc, self.cls, self.pkg, self.id = (a.get(k, "") for k in ("text", "content-desc", "class", "package", "resource-id"))
        self.clickable, self.enabled = a.get("clickable") == "true", a.get("enabled") == "true"
        self.focused, self.selected, self.checked = (a.get(k) == "true" for k in ("focused", "selected", "checked"))
        self.scrollable = a.get("scrollable") == "true"
        self.box = tuple(int(n) for n in re.findall(r"-?\d+", a.get("bounds", "[0,0][0,0]")))
        self.parents = parents

    @property
    def label(self):
        return self.text or self.desc

    @property
    def centre(self):
        l, t, r, b = self.box
        return (l + r) // 2, (t + b) // 2

    def target(self):
        """The nearest thing around these words that takes a tap."""
        for node in [self, *reversed(self.parents)]:
            if node.clickable:
                return node
        return self


class Phone:
    def __init__(self, out, lang):
        self.out, self.lang, self.shots = out, lang, 0
        os.makedirs(out, exist_ok=True)
        self.trace = open(os.path.join(out, "trace.jsonl"), "a", encoding="utf-8")
        self.words = {}
        for folder in ("values", "values-zh") if lang == "zh" else ("values",):
            for path in glob.glob(f"app/src/main/res/{folder}/*.xml"):
                for item in ET.parse(path).getroot().iter("string"):
                    raw = "".join(item.itertext())
                    self.words[item.get("name")] = raw.replace("\\'", "'").replace('\\"', '"').replace("\\n", "\n").strip('"')

    # -- plumbing
    def adb(self, *args, **kw):
        return run("adb", *args, **kw)

    def sh(self, line, **kw):
        return run("adb", "shell", line, **kw)

    def log(self, **line):
        line = {"at": time.strftime("%H:%M:%S"), **line}
        said = re.sub(r"\b\d{1,3}(?:(?:\.|%2E)\d{1,3}){3}\b", "<address>", json.dumps(line, ensure_ascii=False))
        print(said, flush=True)
        self.trace.write(said + "\n")
        self.trace.flush()

    def shot(self, name):
        self.shots += 1
        file = f"{self.shots:03d}-{re.sub('[^a-zA-Z0-9]+', '-', name)[:60]}.png"
        with open(os.path.join(self.out, file), "wb") as handle:
            handle.write(self.adb("exec-out", "screencap", "-p", binary=True))
        return file

    # -- what is on the screen
    def look(self):
        for attempt in range(6):
            said = self.sh("rm -f /sdcard/u.xml; uiautomator dump /sdcard/u.xml 2>&1; cat /sdcard/u.xml 2>/dev/null", timeout=90)
            at = said.find("<?xml")
            if at >= 0:
                try:
                    screen = self.nodes(ET.fromstring(said[at:].strip()))
                    # A slow emulator's own complaint about another app: a person presses Wait and goes on.
                    stuck = next((n.text for n in screen if n.text.endswith("isn't responding")), None)
                    if stuck and "LumenBox" not in stuck:
                        self.log(emulator=stuck)
                        self.tap(*next(n for n in screen if n.text == "Wait").centre)
                        time.sleep(3)
                        continue
                    return screen
                except ET.ParseError:
                    pass
            time.sleep(1)
        self.log(note="screen could not be read", said=said[:200])
        return []

    def nodes(self, root):
        found = []

        def walk(element, parents):
            node = Node(element, parents) if element.tag == "node" else None
            if node:
                found.append(node)
            for child in element:
                walk(child, parents + [node] if node else parents)
        walk(root, [])
        return found

    def word(self, key, *args):
        """The app's own words for a string resource, as a pattern: blanks match anything unless given."""
        pattern = re.escape(self.words[key])
        for index in range(1, 9):
            given = re.escape(str(args[index - 1])) if len(args) >= index else ".*?"
            pattern = re.sub(rf"%(?:{index}\\?\$)?[sd]" if index == 1 else rf"%{index}\\?\$[sd]", lambda _: given, pattern)
        return re.compile("^" + pattern + "$", re.S)

    def find(self, what, screen=None, every=False, last=False):
        pattern = what if isinstance(what, re.Pattern) else re.compile("^" + re.escape(what) + "$", re.S)
        hits = [n for n in (screen if screen is not None else self.look()) if (n.text and pattern.search(n.text)) or (n.desc and pattern.search(n.desc))]
        return hits if every else (hits[-1 if last else 0] if hits else None)

    def wait(self, what, seconds=20, gone=False):
        end = time.time() + seconds
        while True:
            hit = self.find(what)
            if (hit is None) == gone:
                return hit if not gone else True
            if time.time() > end:
                return None
            time.sleep(0.6)

    def texts(self, screen=None):
        return [n.label for n in (screen if screen is not None else self.look()) if n.label]

    def focus(self):
        """Which app has the screen."""
        found = re.search(r"mCurrentFocus=.*?\s(\S+?)/", self.sh("dumpsys window | grep mCurrentFocus"))
        return found.group(1) if found else self.sh("dumpsys window | grep mCurrentFocus").strip()

    # -- what a person does
    def tap(self, x, y):
        self.sh(f"input tap {int(x)} {int(y)}")

    def press(self, what, seconds=20, last=False):
        end = time.time() + seconds
        while True:
            hit = self.find(what, last=last)
            if hit:
                self.tap(*hit.target().centre)
                self.log(tap=hit.label[:80])
                time.sleep(0.5)
                return hit
            if time.time() > end:
                raise AssertionError(f"nothing to tap: {getattr(what, 'pattern', what)}; on screen: {self.texts()[:40]}")
            time.sleep(0.6)

    def back(self):
        self.sh("input keyevent 4")
        self.log(back=True)
        time.sleep(0.8)

    def scroll(self, up=False):
        a, b = (0.4, 0.75) if up else (0.75, 0.4)
        w, h = self.size
        self.sh(f"input swipe {w // 2} {int(h * a)} {w // 2} {int(h * b)} 400")
        time.sleep(0.5)

    @property
    def size(self):
        if not hasattr(self, "_size"):
            self._size = tuple(int(n) for n in re.search(r"(\d+)x(\d+)", self.sh("wm size")).groups())
        return self._size

    def open_link(self, uri):
        self.sh(f"am start -W -a android.intent.action.VIEW -d '{uri}' {APP}")

    def start(self):
        self.sh(f"am start -W -n {APP}/.app.MainActivity")
        time.sleep(1)

    # -- the keyboard
    def keyboard(self):
        """Where the keyboard is, or None while it is away."""
        said = self.sh("dumpsys input_method")
        if "mInputShown=true" not in said:
            return None
        window = self.sh("dumpsys window InputMethod")
        region = re.search(r"touchable region=SkRegion\(\((\d+),(\d+),(\d+),(\d+)\)", window)
        return tuple(int(n) for n in region.groups()) if region else (0, 0, 0, 0)

    def field(self, screen=None):
        """The box a message is written in: the lowest one on the screen."""
        boxes = [n for n in (screen if screen is not None else self.look()) if "EditText" in n.cls]
        return boxes[-1] if boxes else None

    def compose(self):
        self.tap(*self.field().centre)
        time.sleep(1)
