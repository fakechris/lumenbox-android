"""Acceptance only, never merged. The two servers and how the app gets into them."""
import glob, json, os, re, subprocess, time, urllib.error, urllib.request
from phone import APP, run


class World:
    def __init__(self, phone, work):
        self.p, self.work = phone, work
        self.web = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        self.host = open(f"{work}/host").read().strip()
        self.said = {name: json.loads(open(f"{work}/{name}/out.json").readline()) for name in ("personal", "org")}

    def ask(self, url, body=None):
        headers = {"authorization": "Bearer walk", "x-agentbox-user": "web:chris", "content-type": "application/json"}
        request = urllib.request.Request(url, None if body is None else json.dumps(body).encode(), headers)
        try:
            return json.loads(self.web.open(request, timeout=30).read() or b"{}")
        except urllib.error.HTTPError as error:
            return {"status": error.code, **json.loads(error.read() or b"{}")}

    def install(self):
        # A slow emulator's dialogs about other apps stay away; the app's own crashes are read from the log.
        self.p.sh("settings put global hide_error_dialogs 1")
        apk = glob.glob("app/build/outputs/apk/debug/*.apk")[0]
        return self.p.adb("install", "-r", "-g", apk, timeout=300)

    def trust(self):
        """The test servers' own certificate authority, as an organisation's administrator installs one."""
        p, ca = self.p, f"{self.work}/ca.pem"
        name = run("openssl", "x509", "-inform", "PEM", "-subject_hash_old", "-in", ca, "-noout").strip()
        p.adb("root"); time.sleep(3); p.adb("wait-for-device")
        folder = "/data/misc/user/0/cacerts-added"
        p.adb("push", ca, "/data/local/tmp/ca.pem")
        return p.sh(f"mkdir -p {folder}; cp /data/local/tmp/ca.pem {folder}/{name}.0; chown -R system:system /data/misc/user/0/cacerts-added; chmod 755 {folder}; chmod 644 {folder}/{name}.0; restorecon -R {folder}; ls -laZ {folder}; am force-stop {APP}")

    def pair_personal(self):
        base = self.said["personal"]["base"]
        lan = self.ask(base + "/api/devices/lan", {"enabled": True})
        shown = self.ask(base + "/api/devices/pairing", {})
        link = shown.get("link", "")
        self.p.log(lan=lan, link=re.sub(r"(pairSecret|hostPub)=[^&]+", r"\1=...", link), shown=None if link else shown)
        self.p.open_link(link)
        time.sleep(6)
        return self.p.texts()

    def confirm_personal(self):
        p = self.p
        p.press("Connect" if p.lang == "en" else p.word("pairing_connect"))
        time.sleep(8)
        return p.texts()

    def sign_in_organisation(self):
        p = self.p
        p.open_link(f"lumenbox://org#server=https%3A%2F%2F{self.host}%3A8443")
        time.sleep(3)
        p.shot("organisation confirm")
        p.press(p.word("organisation_discovery_continue"))
        time.sleep(2)
        p.shot("organisation address")
        p.log(screen=p.texts())
        if not p.wait(p.word("organisation_sign_in_provider_button"), 6):
            p.press(p.word("organisation_discovery_start"), 8)
        p.press(p.word("organisation_sign_in_provider_button"), 20)
        time.sleep(5)
        p.shot("browser")
        back = json.loads(self.web.open("http://127.0.0.1:8444/callback").read())["uri"]
        p.open_link(back)
        time.sleep(6)
        return p.texts()


class Server:
    """One of the two servers, asked from beside the phone: what makes things wait, and what it holds for certain."""

    def __init__(self, world, name):
        self.w, self.name, self.said = world, name, world.said[name]
        made = world.ask(self.said["base"] + "/api/client-tokens", {"name": "driver", "scopes": ["agents:read", "work:read", "work:decide", "chat:read", "chat:write", "devices:manage"]})
        self.token = made.get("token") or made.get("secret")
        assert self.token, made
        self.count = 0

    def v1(self, method, path, body=None):
        self.count += 1
        headers = {"authorization": f"Bearer {self.token}", "content-type": "application/json", "idempotency-key": f"driver-{self.count}-{time.time_ns()}"}
        request = urllib.request.Request(self.said["base"] + "/api/v1" + path, None if body is None else json.dumps(body).encode(), headers, method=method)
        try:
            return json.loads(self.w.web.open(request, timeout=30).read() or b"{}")
        except urllib.error.HTTPError as error:
            return {"status": error.code, **json.loads(error.read() or b"{}")}

    def prompt(self, text, conversation="main"):
        return self.w.ask(self.said["base"] + "/api/prompt", {"agent": self.said["agent"], "text": text, "conversation": conversation})

    def inbox(self):
        """What waits for an answer, as this server lists it."""
        return [item for item in self.v1("GET", "/inbox").get("items", []) if item.get("decision")]

    def devices(self):
        return [(d["id"], d["name"]) for d in self.w.ask(self.said["base"] + "/api/devices").get("devices", [])]

    def heard(self, conversation=None):
        """Every message a person sent to Ada, in order, from the server's own log of messages taken in."""
        path = f"{self.w.work}/{self.name}/home/messages.jsonl"
        rows = [json.loads(line) for line in open(path, encoding="utf-8")] if os.path.exists(path) else []
        return [row["text"] for row in rows if row.get("channel") == "client-api" and row.get("via", "").startswith("device:")]
