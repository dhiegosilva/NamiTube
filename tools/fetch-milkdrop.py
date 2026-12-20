#!/usr/bin/env python3
"""Fetches the MilkDrop presets and textures for the native MilkDrop visualizer (projectM, ui/MilkdropView.kt).

The presets are the original .milk files of the ones YourTube showed through butterchurn (tools/milkdrop-presets.txt, same
names, so the "switched off" list in the visualizer settings still applies), from jberg/butterchurn-presets at a pinned commit;
the textures some of them use come from that repository's imageData.js.
Output: app/src/main/assets/milkdrop/{presets/*.milk,textures/*.jpg,LICENSE}.
    python3 -I tools/fetch-milkdrop.py
"""
import base64, hashlib, io, os, re, shutil, sys, tarfile, urllib.request

COMMIT = "c10e2616762f262de898e5d4c1f162a3e01340c1"
SHA256 = "c3157b55f658e2825878407e21914b11af2db57951668760c4bd0a8995cab264"
# butterchurn's image names -> the file names MilkDrop's presets ask for (sampler_<name>)
TEXTURES = {"cloudsImage": "clouds2"}

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
dl = os.path.join(root, "build", "milkdrop", "dl", f"butterchurn-presets-{COMMIT[:7]}.tar.gz")
out = os.path.join(root, "app", "src", "main", "assets", "milkdrop")
os.makedirs(os.path.dirname(dl), exist_ok=True)
if not os.path.exists(dl):
    urllib.request.urlretrieve(f"https://codeload.github.com/jberg/butterchurn-presets/tar.gz/{COMMIT}", dl)
data = open(dl, "rb").read()
if hashlib.sha256(data).hexdigest() != SHA256:
    os.remove(dl); sys.exit("checksum mismatch")

names = [l.strip() for l in open(os.path.join(root, "tools", "milkdrop-presets.txt"), encoding="utf-8")
         if l.strip() and not l.startswith("#")]
shutil.rmtree(out, ignore_errors=True)
os.makedirs(os.path.join(out, "presets")); os.makedirs(os.path.join(out, "textures"))
tar = tarfile.open(fileobj=io.BytesIO(data))
members = {m.name.split("/", 1)[1]: m for m in tar.getmembers() if "/" in m.name}
# file names may end in spaces before ".milk" (butterchurn's names do not); one name already ends in ".milk"
milk = {k[len("presets/milkdrop/"):-len(".milk")].strip(): m for k, m in members.items()
        if k.startswith("presets/milkdrop/") and k.endswith(".milk")}
missing = []
for n in names:
    m = milk.get(n) or milk.get(n.removesuffix(".milk"))
    if m is None:
        missing.append(n); continue
    with open(os.path.join(out, "presets", n + ".milk"), "wb") as f:
        f.write(tar.extractfile(m).read())
images = tar.extractfile(members["imageData.js"]).read().decode()
for name, kind, b64 in re.findall(r'(\w+):\s*\{\s*data:\s*"data:image/(\w+);base64,([^"]+)"', images):
    ext = "jpg" if kind == "jpeg" else kind
    with open(os.path.join(out, "textures", f"{TEXTURES.get(name, name)}.{ext}"), "wb") as f:
        f.write(base64.b64decode(b64))
with open(os.path.join(out, "LICENSE"), "wb") as f:
    f.write(tar.extractfile(members["LICENSE"]).read())
print(f"{len(names) - len(missing)} presets, {len(os.listdir(os.path.join(out, 'textures')))} textures in "
      f"{os.path.relpath(out, root)}" + (f"; missing: {missing}" if missing else ""))
