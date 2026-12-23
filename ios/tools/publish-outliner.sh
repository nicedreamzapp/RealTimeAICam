#!/bin/bash
# QUALITY's outliner (YOLOE-26s) is not in the app (Matt 12/20: "Download on fast phones only"). This compiles
# ServerModels/yoloe26s_pf.mlpackage the way Xcode does, writes manifest.json (each file's size and SHA-256, the
# format VisionModelStore and OutlinerStore read), copies the folder to our server beside the describer models and
# checks every file the URL serves against the manifest. The folder name must match OutlinerStore.version; a new
# model gets a new name.
#   tools/publish-outliner.sh            build + upload + verify
#   tools/publish-outliner.sh --verify   verify what the server serves now
set -euo pipefail

VERSION="outliner-yoloe26s-v1"
HOST="ineedhemp"                                        # ssh alias (rules/sites.md)
REMOTE_DIR="domains/ineedhemp.com/public_html/models/rtcam/$VERSION"
URL="https://ineedhemp.com/models/rtcam/$VERSION"
HERE="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${TMPDIR:-/tmp}/$VERSION"

verify() {
    local tmp; tmp="$(mktemp -d)"
    curl -fsS "$URL/manifest.json" -o "$tmp/manifest.json"
    /usr/bin/python3 - "$tmp" "$URL" <<'PY'
import hashlib, json, sys, urllib.request, urllib.parse
tmp, url = sys.argv[1], sys.argv[2]
m = json.load(open(f"{tmp}/manifest.json"))
for f in m["files"]:
    h, n = hashlib.sha256(), 0
    with urllib.request.urlopen(f"{url}/{urllib.parse.quote(f['name'])}") as r:
        while chunk := r.read(1 << 20):
            h.update(chunk); n += len(chunk)
    ok = n == f["size"] and h.hexdigest() == f["sha256"]
    print(("ok  " if ok else "BAD ") + f"{f['name']} {n} {h.hexdigest()}")
    if not ok: sys.exit(1)
print(f"served and checked: {url}/manifest.json ({sum(f['size'] for f in m['files'])} bytes)")
PY
    rm -rf "$tmp"
}

if [ "${1:-}" = "--verify" ]; then verify; exit 0; fi

rm -rf "$OUT" && mkdir -p "$OUT"
xcrun coremlcompiler compile "$HERE/ServerModels/yoloe26s_pf.mlpackage" "$OUT" --deployment-target 17.0 --platform ios >/dev/null
/usr/bin/python3 - "$OUT" "$VERSION" <<'PY'
import hashlib, json, os, sys
root, version = sys.argv[1], sys.argv[2]
files = []
for d, _, names in os.walk(root):
    for n in sorted(names):
        p = os.path.join(d, n); rel = os.path.relpath(p, root)
        if rel == "manifest.json": continue
        files.append({"name": rel, "size": os.path.getsize(p), "sha256": hashlib.sha256(open(p, "rb").read()).hexdigest()})
files.sort(key=lambda f: f["name"])
json.dump({"version": version, "files": files}, open(os.path.join(root, "manifest.json"), "w"), indent=2)
print(json.dumps(files, indent=2))
PY
ssh "$HOST" "mkdir -p '$REMOTE_DIR'"
rsync -a --delete "$OUT/" "$HOST:$REMOTE_DIR/"
ssh "$HOST" "find '$REMOTE_DIR' -type d -exec chmod 755 {} + && find '$REMOTE_DIR' -type f -exec chmod 644 {} +"
verify
