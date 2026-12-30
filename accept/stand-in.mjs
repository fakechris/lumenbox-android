// Acceptance only, never merged. TLS in front of a scripted LumenBox server, with a stand-in for the vendor's sign-in:
// the app does its own PKCE start and exchange, and the exchange is answered with a device the real server signs in.
import { createHash, randomBytes } from "node:crypto";
import { appendFileSync, readFileSync } from "node:fs";
import http from "node:http";
import https from "node:https";

const [, , upstream, port, keyFile, certFile, logFile, host] = process.argv;
const target = new URL(upstream);
const admin = { authorization: "Bearer walk", "x-agentbox-user": "web:chris", "content-type": "application/json" };
const starts = new Map();
let down = false;
let last;
const sockets = new Set();
const log = line => appendFileSync(logFile, `${JSON.stringify({ at: new Date().toISOString(), ...line })}\n`);
const read = req => new Promise(done => { const parts = []; req.on("data", c => parts.push(c)); req.on("end", () => done(Buffer.concat(parts))); });
const json = (res, status, body) => { res.writeHead(status, { "content-type": "application/json" }); res.end(JSON.stringify(body)); };

async function handle(req, res) {
  if (down) { req.socket.destroy(); return; }
  const url = new URL(req.url, `https://${host}`);
  if (url.pathname === "/api/v1/auth/providers") return json(res, 200, { items: [{ id: "dingtalk", type: "dingtalk", displayName: "Stand-in sign-in" }] });
  if (url.pathname === "/api/v1/auth/oauth/start") {
    const body = JSON.parse(await read(req));
    const code = randomBytes(24).toString("base64url");
    starts.set(code, body);
    last = { code, state: body.state, redirectUri: body.redirectUri };
    log({ start: body.provider });
    return json(res, 200, { authorizationUrl: `https://${host}:${port}/stand-in`, state: body.state, expiresAt: new Date(Date.now() + 600_000).toISOString() });
  }
  if (url.pathname === "/stand-in") { res.writeHead(200, { "content-type": "text/html" }); return res.end("<h1>Stand-in sign-in</h1>"); }
  if (url.pathname === "/api/v1/auth/oauth/exchange") {
    const body = JSON.parse(await read(req));
    const start = starts.get(body.code);
    starts.delete(body.code);
    const challenge = createHash("sha256").update(body.codeVerifier).digest("base64url");
    if (!start || start.codeChallenge !== challenge || start.redirectUri !== body.redirectUri) return json(res, 400, { code: "auth-code-invalid", error: "no" });
    const shown = await (await fetch(new URL("/api/devices/pairing", target), { method: "POST", headers: admin, body: "{}" })).json();
    const code = /code=([^&]+)/.exec(shown.link ?? "")?.[1];
    const { codeVerifier, redirectUri, provider, ...device } = body;
    const paired = await fetch(new URL("/api/v1/auth/pair", target), { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ ...device, code }) });
    log({ exchange: paired.status });
    return json(res, paired.status, await paired.json());
  }
  const body = await read(req);
  if (req.method !== "GET" && !url.pathname.includes("/auth/")) log({ method: req.method, path: url.pathname, body: body.toString("utf8").slice(0, 2000) });
  const headers = { ...req.headers };
  delete headers["transfer-encoding"];
  if (body.length > 0) headers["content-length"] = String(body.length);
  const up = http.request({ host: target.hostname, port: target.port, method: req.method, path: req.url, headers }, answer => {
    res.writeHead(answer.statusCode, answer.headers); answer.pipe(res);
  });
  up.on("error", () => res.destroy());
  res.on("close", () => up.destroy());
  up.end(body);
}
const server = https.createServer({ key: readFileSync(keyFile), cert: readFileSync(certFile) }, (req, res) => {
  handle(req, res).catch(error => { log({ error: String(error) }); res.destroy(); });
});
server.on("connection", socket => { if (down) return socket.destroy(); sockets.add(socket); socket.on("close", () => sockets.delete(socket)); });
server.listen(Number(port), "0.0.0.0");
// The driver's own side door, on loopback: what to give the app back, and whether this server can be reached.
http.createServer((req, res) => {
  if (req.url === "/callback") return json(res, last ? 200 : 404, last ? { uri: `${last.redirectUri}?code=${last.code}&state=${encodeURIComponent(last.state)}` } : {});
  if (req.url === "/down") { down = true; for (const socket of sockets) socket.destroy(); return json(res, 200, { down }); }
  if (req.url === "/up") { down = false; return json(res, 200, { down }); }
  json(res, 404, {});
}).listen(Number(port) + 1, "127.0.0.1");
