#!/usr/bin/env bash
# Acceptance only, never merged. Two scripted LumenBox servers: a personal one and an organisation's.
#   servers.sh <lumenbox checkout> <work dir> <en|zh>
set -euo pipefail
SERVER="$1"; WORK="$2"; SPEAK="$3"; HERE="$(cd "$(dirname "$0")" && pwd)"
# This machine's own address, which the emulator reaches too.
HOST="${ACCEPT_HOST:-$(hostname -I | awk '{print $1}')}"; echo "$HOST" > "$WORK/host"
mkdir -p "$WORK/personal/home" "$WORK/org/home"
start() { # name, extra env...
  local name="$1"; shift
  (cd "$SERVER" && exec env "$@" AGENTBOX_HOME="$WORK/$name/home" WALK_LANG="$SPEAK" node --experimental-transform-types "scripts/$name-accept-fixture.ts") > "$WORK/$name/out.json" 2> "$WORK/$name/server.log" < /dev/null &
  echo $! > "$WORK/$name/pid"
  for _ in $(seq 1 90); do [ -s "$WORK/$name/out.json" ] && break; sleep 1; done
  test -s "$WORK/$name/out.json" || { tail -40 "$WORK/$name/server.log"; exit 1; }
}
said() { python3 -c "import json;print(json.loads(open('$WORK/$1/out.json').readline())['$2'])"; }
cp "$SERVER/scripts/conversation-walk-fixture.ts" "$SERVER/scripts/personal-accept-fixture.ts"
# The organisation's: the same scripted server, set up as an organisation of two from the start.
sed 's/installation: { mode: "single-machine", ownerId: "chris" },/installation: { mode: "organisation" },/; s/identities: \["web:chris", linkedSignIn\] }\]/identities: ["web:chris", linkedSignIn] }, { id: "other", name: "Other", role: "driver", identities: ["web:other"] }]/' "$SERVER/scripts/conversation-walk-fixture.ts" > "$SERVER/scripts/org-accept-fixture.ts"
grep -q 'mode: "organisation" },$' "$SERVER/scripts/org-accept-fixture.ts"
start personal ACCEPT=1
start org AGENTBOX_PUBLIC_URL="https://$HOST:8443"
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=Acceptance test CA" -addext "keyUsage=critical,keyCertSign,cRLSign" -keyout "$WORK/ca.key" -out "$WORK/ca.pem" 2>/dev/null
openssl req -newkey rsa:2048 -nodes -subj "/CN=accept" -keyout "$WORK/tls.key" -out "$WORK/tls.csr" 2>/dev/null
printf 'subjectAltName=IP:%s\nextendedKeyUsage=serverAuth\n' "$HOST" > "$WORK/san"
openssl x509 -req -in "$WORK/tls.csr" -CA "$WORK/ca.pem" -CAkey "$WORK/ca.key" -CAcreateserial -days 30 -extfile "$WORK/san" -out "$WORK/tls.pem" 2>/dev/null
node "$HERE/stand-in.mjs" "$(said org base)" 8443 "$WORK/tls.key" "$WORK/tls.pem" "$WORK/org/requests.jsonl" "$HOST" > "$WORK/org/stand-in.log" 2>&1 < /dev/null &
echo $! > "$WORK/org/stand-in.pid"
sleep 1
echo "personal $(said personal base) org $(said org base)"
