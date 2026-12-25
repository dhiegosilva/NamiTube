#!/usr/bin/env python3
"""Builds the icon packs of the app from free icon sets.

Downloads the pinned data packages of the sets (the @iconify-json ones on npm; nothing in them is run), checks their SHA-256,
and writes
  app/src/main/res/drawable/<prefix>_<name>.xml   one Android vector per icon and pack
  app/src/main/res/layout/…_<pack>.xml            the player controls with that pack's icons
  app/src/main/kotlin/…/ui/IconPackData.kt        which drawable stands for which, per pack
The results are committed, so building the app needs neither this script nor the network. Run it again after changing ICONS.

    python3 -I tools/fetch-icons.py
"""
import hashlib
import io
import json
import os
import re
import sys
import tarfile
import urllib.request
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app/src/main/res")
KOTLIN = os.path.join(ROOT, "app/src/main/kotlin/io/github/dhiegosilva/yourtube/ui/IconPackData.kt")

# set name -> (version, SHA-256 of the npm tarball)
SETS = {
    "solar": ("1.2.18", "bd32e9954df348ff2c316d7390f11690852088fc74a03892a701441205c0207c"),
    "ph": ("1.2.2", "e3a582a047d9829fc7e8842c660d8065e598d1b68bb58cb68e75a1f1e5a614cc"),
    "lucide": ("1.2.169", "0c99802a0ff59e851ada344f35f955b78dc559543f50aaa35117e4ce3a5481b8"),
    "material-symbols": ("1.2.103", "d512d115f6d766abfac391affa5f42a20c03c0f7270cebafbf4bc27916c256b5"),
}

# pack id -> (resource prefix, set, suffix of the set's icon names)
PACKS = {
    "broken": ("isb", "solar", "-broken"),
    "duotone": ("isd", "solar", "-bold-duotone"),
    "phosphor": ("iph", "ph", ""),
    "lucide": ("ilu", "lucide", ""),
}

# Solar draws its transport controls solid in both packs: broken or two-tone, the big play and pause buttons of the players fall apart
SOLID = ("play", "pause", "next", "prev")

# name -> (solar, phosphor, lucide, material). "material" is only for icons the app had no drawing of its own for:
# those become the "classic" pack (res/drawable/ic_<name>.xml). None there = the hand-drawn ic_<name>.xml stays.
ICONS = {
    "account": ("user-circle", "user-circle", "circle-user-round", None),
    "add": ("add-circle", "plus", "plus", None),
    "autoplay": ("infinity", "infinity", "infinity", None),
    "back": ("arrow-left", "arrow-left", "arrow-left", None),
    "channels": ("users-group-rounded", "users-three", "users", None),
    "chevron": ("alt-arrow-right", "caret-right", "chevron-right", None),
    "close": ("close", "x", "x", None),
    "dislike": ("dislike", "thumbs-down", "thumbs-down", None),
    "download_done": ("check-circle", "check-circle", "circle-check", None),
    "download": ("download-minimalistic", "download-simple", "download", None),
    "expand_more": ("alt-arrow-down", "caret-down", "chevron-down", None),
    "folder": ("folder", "folder", "folder", None),
    "fullscreen_exit": ("quit-full-screen", "arrows-in", "minimize", None),
    "fullscreen": ("full-screen", "arrows-out", "maximize", None),
    "headphones": ("headphones-round", "headphones", "headphones", None),
    "history": ("history", "clock-counter-clockwise", "history", None),
    "home_outline": ("home-2", "house", "house", None),
    "home": ("home-2", "house", "house", None),
    "like": ("like", "thumbs-up", "thumbs-up", None),
    "lyrics": ("microphone-3", "microphone-stage", "mic-vocal", None),
    "mix": ("magic-stick-3", "magic-wand", "wand-sparkles", None),
    "music": ("music-note-2", "music-notes", "music", None),
    "next": ("skip-next", "skip-forward", "skip-forward", None),
    "pause": ("pause", "pause", "pause", None),
    "play": ("play", "play", "play", None),
    "playlist": ("playlist", "playlist", "list-video", None),
    "prev": ("skip-previous", "skip-back", "skip-back", None),
    "queue": ("playlist-2", "queue", "list-music", None),
    "remote": ("devices", "devices", "monitor-smartphone", None),
    "search": ("magnifer", "magnifying-glass", "search", None),
    "settings": ("settings", "gear-six", "settings", None),
    "share": ("share", "share-network", "share-2", None),
    "skip": ("rewind-forward", "fast-forward", "fast-forward", None),
    "star": ("star", "star", "star", None),
    "subs": ("play-stream", "monitor-play", "tv-minimal-play", None),
    "video": ("play-circle", "play-circle", "circle-play", None),
    "vis": ("soundwave", "waveform", "audio-lines", None),
    "volume_down": ("volume-small", "speaker-low", "volume-1", None),
    "volume_up": ("volume-loud", "speaker-high", "volume-2", None),
    "you": ("user", "user", "user-round", None),
    # menus and settings
    "more": ("menu-dots", "dots-three-vertical", "ellipsis-vertical", "more-vert-rounded"),
    "check": ("check-circle", "check", "check", "check-rounded"),
    "trash": ("trash-bin-minimalistic", "trash", "trash-2", "delete-rounded"),
    "play_next": ("forward", "queue", "list-start", "playlist-play-rounded"),
    "queue_add": ("add-square", "list-plus", "list-plus", "playlist-add-rounded"),
    "radio": ("station", "radio", "radio", "radio-rounded"),
    "restart": ("restart", "arrow-counter-clockwise", "rotate-ccw", "replay-rounded"),
    "palette": ("palette", "palette", "palette", "palette-rounded"),
    "font": ("text-field", "text-aa", "type", "text-fields-rounded"),
    "language": ("global", "translate", "languages", "globe-rounded"),
    "info": ("info-circle", "info", "info", "info-rounded"),
    "speed": ("playback-speed", "gauge", "gauge", "speed-rounded"),
    "captions": ("subtitles", "subtitles", "captions", "subtitles-rounded"),
    "tune": ("tuning-2", "sliders-horizontal", "sliders-horizontal", "tune-rounded"),
    "stats": ("chart-2", "chart-bar", "chart-column", "bar-chart-rounded"),
    "image": ("gallery", "image", "image", "image-rounded"),
    "moon": ("moon", "moon", "moon", "dark-mode-rounded"),
    "glass": ("waterdrop", "drop", "droplet", "blur-on-rounded"),
    "icons": ("widget-5", "shapes", "shapes", "category-rounded"),
    "shuffle": ("shuffle", "shuffle", "shuffle", "shuffle-rounded"),
    "repeat": ("repeat", "repeat", "repeat", "repeat-rounded"),
    "repeat_one": ("repeat-one", "repeat-once", "repeat-1", "repeat-one-rounded"),
    "link_off": ("link-broken", "link-break", "unlink", "link-off-rounded"),
    "heart": ("heart", "heart", "heart", "favorite-rounded"),
    "code": ("code", "code", "code", "code-rounded"),
    # settings
    "pip": ("pip", "picture-in-picture", "picture-in-picture-2", "picture-in-picture-alt-rounded"),
    "wifi": ("wi-fi", "wifi-high", "wifi", "wifi-rounded"),
    "cellular": ("signal", "cell-signal-full", "signal", "signal-cellular-alt-rounded"),
    "storage": ("database", "database", "database", "database-rounded"),
    "paint": ("paint-roller", "paint-brush", "paint-roller", "format-paint-rounded"),
    "key": ("key", "key", "key-round", "key-rounded"),
    "coffee": ("tea-cup", "coffee", "coffee", "coffee-rounded"),
    "document": ("document-text", "file-text", "file-text", "description-rounded"),
    "phone": ("smartphone", "device-mobile", "smartphone", "smartphone-outline"),
    "game": ("gamepad", "game-controller", "gamepad-2", "sports-esports-rounded"),
    # kinds of SponsorBlock segments
    "money": ("hand-money", "hand-coins", "hand-coins", "paid-rounded"),
    "megaphone": ("user-speak", "megaphone", "megaphone", "campaign-rounded"),
    "bell": ("bell", "bell", "bell", "notifications-rounded"),
    "clapper": ("clapperboard-play", "film-slate", "clapperboard", "movie-rounded"),
    "flag": ("flag", "flag", "flag", "flag-rounded"),
    "eye": ("eye", "eye", "eye", "visibility-rounded"),
    "chat": ("chat-round", "chat-circle", "message-circle", "chat-bubble-rounded"),
}

NUM = re.compile(r"[-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?")
ARGS = {"m": 2, "l": 2, "h": 1, "v": 1, "c": 6, "s": 4, "q": 4, "t": 2, "a": 7, "z": 0}


def clean_path(d):
    """SVG path data with every number set apart: Android's parser trips over packed arc flags ("0 011 2")."""
    i, out, cmd = 0, [], None
    while i < len(d):
        ch = d[i]
        if ch in " ,\t\r\n":
            i += 1
            continue
        if ch.lower() in ARGS and ch.isalpha():
            cmd = ch
            i += 1
            if cmd.lower() == "z":
                out.append(cmd)
                continue
        n = ARGS[cmd.lower()]
        vals = []
        for k in range(n):
            while i < len(d) and d[i] in " ,\t\r\n":
                i += 1
            if cmd.lower() == "a" and k in (3, 4):   # the two flags are one character each
                vals.append(d[i])
                i += 1
                continue
            m = NUM.match(d, i)
            if not m:
                raise ValueError(f"bad path data at {i}: {d}")
            vals.append(m.group())
            i = m.end()
        out.append(cmd + " ".join(vals))
        if cmd == "m":
            cmd = "l"      # more pairs after a move are lines
        elif cmd == "M":
            cmd = "L"
    return "".join(out)


def f(x):
    return f"{round(x, 3):g}"


def shape(tag, a):
    if tag == "path":
        return clean_path(a["d"])
    if tag in ("circle", "ellipse"):
        cx, cy = float(a.get("cx", 0)), float(a.get("cy", 0))
        rx = float(a.get("r", a.get("rx", 0)))
        ry = float(a.get("r", a.get("ry", 0)))
        return f"M{f(cx - rx)} {f(cy)}a{f(rx)} {f(ry)} 0 1 0 {f(2 * rx)} 0a{f(rx)} {f(ry)} 0 1 0 {f(-2 * rx)} 0z"
    if tag == "rect":
        x, y, w, h = (float(a.get(k, 0)) for k in ("x", "y", "width", "height"))
        rx = float(a.get("rx", a.get("ry", 0)))
        ry = float(a.get("ry", rx))
        rx, ry = min(rx, w / 2), min(ry, h / 2)
        if not rx:
            return f"M{f(x)} {f(y)}h{f(w)}v{f(h)}h{f(-w)}z"
        return (f"M{f(x + rx)} {f(y)}h{f(w - 2 * rx)}a{f(rx)} {f(ry)} 0 0 1 {f(rx)} {f(ry)}v{f(h - 2 * ry)}"
                f"a{f(rx)} {f(ry)} 0 0 1 {f(-rx)} {f(ry)}h{f(2 * rx - w)}a{f(rx)} {f(ry)} 0 0 1 {f(-rx)} {f(-ry)}"
                f"v{f(2 * ry - h)}a{f(rx)} {f(ry)} 0 0 1 {f(rx)} {f(-ry)}z")
    if tag == "line":
        return f"M{a.get('x1', 0)} {a.get('y1', 0)}L{a.get('x2', 0)} {a.get('y2', 0)}"
    if tag in ("polyline", "polygon"):
        p = NUM.findall(a["points"])
        return "M" + "L".join(f"{p[i]} {p[i + 1]}" for i in range(0, len(p), 2)) + ("z" if tag == "polygon" else "")
    raise ValueError(f"unsupported element <{tag}>")


def paths(el, inherited):
    """(path data, attributes) of every drawn element, with what its groups hand down."""
    tag = el.tag.split("}")[-1]
    a = dict(inherited)
    for k, v in el.attrib.items():
        if k == "opacity" and "opacity" in a:
            v = str(float(a["opacity"]) * float(v))
        a[k] = v
    if "transform" in a:
        raise ValueError("transform not supported")
    if tag in ("g", "svg"):
        for child in el:
            yield from paths(child, a)
        return
    yield shape(tag, a), a


def vector(body, width, height, source):
    root = ET.fromstring(f"<svg>{body}</svg>")
    out = []
    for d, a in paths(root, {}):
        attrs = [f'android:pathData="{d}"']
        alpha = float(a.get("opacity", 1))
        if a.get("fill", "#000") != "none":
            attrs.append('android:fillColor="#FFFFFFFF"')
            fa = alpha * float(a.get("fill-opacity", 1))
            if fa < 1:
                attrs.append(f'android:fillAlpha="{f(fa)}"')
            if a.get("fill-rule") == "evenodd":
                attrs.append('android:fillType="evenOdd"')
        if a.get("stroke", "none") != "none":
            attrs.append('android:strokeColor="#FFFFFFFF"')
            attrs.append(f'android:strokeWidth="{a.get("stroke-width", "1")}"')
            if a.get("stroke-linecap"):
                attrs.append(f'android:strokeLineCap="{a["stroke-linecap"]}"')
            if a.get("stroke-linejoin"):
                attrs.append(f'android:strokeLineJoin="{a["stroke-linejoin"]}"')
            sa = alpha * float(a.get("stroke-opacity", 1))
            if sa < 1:
                attrs.append(f'android:strokeAlpha="{f(sa)}"')
        out.append("    <path " + "\n        ".join(attrs) + " />")
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            f"<!-- {source}; written by tools/fetch-icons.py -->\n"
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="24dp" android:height="24dp"\n'
            f'    android:viewportWidth="{width}" android:viewportHeight="{height}">\n'
            + "\n".join(out) + "\n</vector>\n")


def fetch(name):
    version, sha = SETS[name]
    cache = os.environ.get("ICON_CACHE")
    path = cache and os.path.join(cache, f"{name}.tgz")
    if path and os.path.isfile(path):
        data = open(path, "rb").read()
    else:
        url = f"https://registry.npmjs.org/@iconify-json/{name}/-/{name}-{version}.tgz"
        data = urllib.request.urlopen(url, timeout=120).read()
    got = hashlib.sha256(data).hexdigest()
    if got != sha:
        sys.exit(f"{name}: wrong checksum {got}")
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as t:   # read in memory, nothing is unpacked to disk
        return json.load(t.extractfile("package/icons.json"))


def icon(data, name):
    """The body and size of an icon; follows aliases."""
    if name in data["icons"]:
        i = data["icons"][name]
        return i["body"], i.get("width", data.get("width", 16)), i.get("height", data.get("height", 16))
    alias = data.get("aliases", {}).get(name)
    if alias is None:
        raise KeyError(name)
    if set(alias) - {"parent"}:
        raise KeyError(f"{name} is a turned or flipped alias")
    return icon(data, alias["parent"])


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as out:
        out.write(text)


# Media3 takes these from attributes of the player views, so each pack gets its own small layouts.
MEDIA3 = {"play_icon": "play", "pause_icon": "pause", "next_icon": "next", "previous_icon": "prev",
          "fullscreen_enter_icon": "fullscreen", "fullscreen_exit_icon": "fullscreen_exit"}


def layouts(pack, prefix):
    attrs = "".join(f'\n    app:{k}="@drawable/{prefix}_{v}"' for k, v in MEDIA3.items())
    head = '<?xml version="1.0" encoding="utf-8"?>\n<!-- written by tools/fetch-icons.py from %s.xml -->\n'
    for base in ("player_view", "music_controls"):
        src = open(os.path.join(RES, "layout", f"{base}.xml"), encoding="utf-8").read()
        src = re.sub(r"^<\?xml[^>]*>\s*(<!--.*?-->\s*)?", "", src, flags=re.S)
        src = src.replace('xmlns:app="http://schemas.android.com/apk/res-auto"', 'xmlns:app="http://schemas.android.com/apk/res-auto"' + attrs, 1)
        write(os.path.join(RES, "layout", f"{base}_{pack}.xml"), head % base + src)


def main():
    data = {n: fetch(n) for n in SETS}
    problems = []
    classic = 0
    for name, (solar, ph, lucide, material) in ICONS.items():
        if material:
            body, w, h = icon(data["material-symbols"], material)
            write(os.path.join(RES, "drawable", f"ic_{name}.xml"), vector(body, w, h, f"Material Symbols {material} (Apache-2.0)"))
            classic += 1
        elif not os.path.isfile(os.path.join(RES, "drawable", f"ic_{name}.xml")):
            problems.append(f"ic_{name}.xml is missing")
        for pack, (prefix, setname, suffix) in PACKS.items():
            source = {"solar": solar, "ph": ph, "lucide": lucide}[setname] + ("-bold" if setname == "solar" and name in SOLID else suffix)
            try:
                body, w, h = icon(data[setname], source)
                label = {"solar": "Solar by 480 Design (CC BY 4.0), converted", "ph": "Phosphor (MIT)", "lucide": "Lucide (ISC)"}[setname]
                write(os.path.join(RES, "drawable", f"{prefix}_{name}.xml"), vector(body, w, h, f"{label}: {source}"))
            except (KeyError, ValueError) as e:
                problems.append(f"{pack}: {name}: {e}")
    if problems:
        sys.exit("\n".join(problems))

    for pack, (prefix, _, _) in PACKS.items():
        layouts(pack, prefix)

    lines = [
        "// Written by tools/fetch-icons.py: change the list there, not here.",
        "package io.github.dhiegosilva.yourtube.ui",
        "",
        "import io.github.dhiegosilva.yourtube.R",
        "",
        "/** The app's own drawable (R.drawable.ic_…) -> the one each pack draws instead. */",
        "internal object IconPackData {",
    ]
    for pack, (prefix, _, _) in PACKS.items():
        lines.append(f"    val {pack}: Map<Int, Int> = mapOf(")
        lines += [f"        R.drawable.ic_{n} to R.drawable.{prefix}_{n}," for n in ICONS]
        lines.append("    )")
        lines.append(f"    val {pack}Player = R.layout.player_view_{pack}")
        lines.append(f"    val {pack}Controls = R.layout.music_controls_{pack}")
    lines.append("}")
    write(KOTLIN, "\n".join(lines) + "\n")
    print(f"{len(ICONS)} icons, {len(PACKS)} packs, {classic} new classic ones")


main()
