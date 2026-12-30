"""Acceptance only, never merged. What was expected, what was seen."""
import json, os, traceback


class Checks:
    def __init__(self, phone, out):
        self.p, self.out, self.rows = phone, out, []

    def check(self, name, ok, seen=None, gap=False):
        """`gap`: a shortfall to name, not a fault that loses, repeats, wrongly sends, removes, traps or hides."""
        row = {"check": name, "ok": bool(ok), **({"gap": True} if gap and not ok else {}), "seen": seen}
        self.rows.append(row)
        self.p.log(**row)
        if not ok:
            self.p.shot(("gap " if gap else "FAIL ") + name)
        self.save()
        return bool(ok)

    def part(self, name, act):
        self.p.log(part=name)
        try:
            act()
        except Exception as error:
            traceback.print_exc()
            self.check(f"{name}: could be carried through", False, str(error)[:700])
        self.p.shot("end of " + name)

    def save(self):
        with open(os.path.join(self.out, "result.json"), "w", encoding="utf-8") as handle:
            json.dump(self.rows, handle, ensure_ascii=False, indent=1)

    def crashes(self):
        said = self.p.adb("logcat", "-d", "-b", "crash")
        self.check("no crash of the app", "com.lumenopen.lumenbox" not in said, said[-1500:] if "com.lumenopen.lumenbox" in said else None)

    def finish(self):
        self.crashes()
        faults = [r for r in self.rows if not r["ok"] and not r.get("gap")]
        gaps = [r for r in self.rows if r.get("gap")]
        self.p.log(done=True, checks=len(self.rows), faults=[r["check"] for r in faults], gaps=[r["check"] for r in gaps])
        return 1 if faults else 0
