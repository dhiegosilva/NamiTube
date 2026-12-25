#!/usr/bin/env python3
"""
Wraps user-visible string literals of the Kotlin sources in tr("…") (see I18n.kt) and collects them.

  tools/i18n-wrap.py report  FILES…   list the literals it would wrap (with file:line)
  tools/i18n-wrap.py apply   FILES…   rewrite the files
  tools/i18n-wrap.py collect FILES…   print every tr("…") / tk("…") key in the sources as a JSON list
  tools/i18n-wrap.py check            compare the keys of all sources with app/src/main/assets/i18n/*.json:
                                      missing and unused entries, placeholders that do not match

The translations are app/src/main/assets/i18n/<lang>.json: {"English text": "translation"}. Add a language there and in I18n.languages.

Templates become numbered placeholders: "Added “${f.name}”" -> tr("Added “{0}”", f.name).
Literals that look like keys, ids, URLs, MIME types, header names or log text are left alone, and so are
comparisons and `when` branches (their meaning would change with the language).
"""
import json, re, sys

def parse_string(src, i):
    """src[i] == '"' (not a raw string). Returns (end index after closing quote, parts)."""
    assert src[i] == '"'
    i += 1; parts = []; buf = []
    while True:
        c = src[i]
        if c == '\\':
            buf.append(src[i:i + 2]); i += 2
        elif c == '"':
            if buf: parts.append(('lit', ''.join(buf)))
            return i + 1, parts
        elif c == '$' and src[i + 1] == '{':
            if buf: parts.append(('lit', ''.join(buf))); buf = []
            j = skip_expr(src, i + 2)
            parts.append(('expr', src[i + 2:j])); i = j + 1
        elif c == '$' and (src[i + 1].isalpha() or src[i + 1] == '_'):
            if buf: parts.append(('lit', ''.join(buf))); buf = []
            m = re.match(r'[A-Za-z_][A-Za-z0-9_]*', src[i + 1:])
            parts.append(('expr', m.group(0))); i += 1 + len(m.group(0))
        else:
            buf.append(c); i += 1

def skip_expr(src, i):
    """Returns the index of the '}' closing a ${ … } that starts at i."""
    depth = 1
    while True:
        c = src[i]
        if c == '"':
            if src.startswith('"""', i): i = src.index('"""', i + 3) + 3
            else: i, _ = parse_string(src, i)
            continue
        if c == "'": i = skip_char(src, i); continue
        if c == '{': depth += 1
        elif c == '}':
            depth -= 1
            if depth == 0: return i
        i += 1

def skip_char(src, i):
    j = i + 1
    if src[j] == '\\': j += 2
    else: j += 1
    while src[j] != "'": j += 1
    return j + 1

def literals(src):
    """Yields (start, end, parts) for every top-level, non-raw string literal outside comments."""
    i, n = 0, len(src)
    while i < n:
        if src.startswith('//', i): i = src.find('\n', i); i = n if i < 0 else i; continue
        if src.startswith('/*', i): i = src.index('*/', i) + 2; continue
        if src.startswith('"""', i): i = src.index('"""', i + 3) + 3; continue
        c = src[i]
        if c == "'": i = skip_char(src, i); continue
        if c == '"':
            end, parts = parse_string(src, i)
            yield i, end, parts; i = end; continue
        i += 1

SKIP = {'ms sans serif', 'segoe ui', 'not paired', 'bad json', 'NamiTube on {0}'}
HEADERS = {'User-Agent', 'Content-Type', 'Content-Length', 'Accept-Language', 'Accept', 'Range', 'Cookie', 'Authorization', 'Origin', 'Referer',
           'Connection', 'Host', 'Location', 'Set-Cookie', 'X-Goog-AuthUser', 'X-Origin', 'X-YouTube-Client-Name', 'X-YouTube-Client-Version'}
NO_CTX = re.compile(r'(Log\.[dwiev]\(|getString\(|putString\(|getStringExtra\(|putExtra\(|optString\(|getJSONObject\(|getJSONArray\(|optJSONObject\(|optJSONArray\(|'
                    r'\.put\(|Regex\(|toRegex\(|parseColor\(|header\(|addHeader\(|setRequestProperty\(|getBoolean\(|putBoolean\(|getInt\(|putInt\(|getLong\(|putLong\(|'
                    r'contains\(|startsWith\(|endsWith\(|equals\(|removePrefix\(|removeSuffix\(|substringAfter\(|substringBefore\(|split\(|replace\(|'
                    r'Intent\(|setAction\(|action ==|getSharedPreferences\(|edit\(|remove\(|has\(|opt\(|optInt\(|optLong\(|optBoolean\(|JSONObject\(|'
                    r'findViewById|createNotificationChannel|setPackage\(|Uri\.parse\(|parse\(|setDataAndType\(|setType\(|type =|mimeType|MimeTypes|'
                    r'getIdentifier\(|Typeface\.create\(|create\(|createFromAsset\(|openRawResource|assets\.open\(|File\(|resolve\(|getQueryParameter\(|appendQueryParameter\(|'
                    r'NotificationChannel\(|const val|@)\s*$')

def skeleton(parts):
    out, k = [], 0
    for kind, v in parts:
        if kind == 'lit': out.append(v)
        else: out.append('{%d}' % k); k += 1
    return ''.join(out)

def is_ui(sk, before, after):
    text = re.sub(r'\{\d+\}', '', sk)
    if not re.search(r'[A-Za-zÀ-ÿ]{2,}', text): return False
    if sk in HEADERS or sk in SKIP or sk == 'NamiTube' or sk.startswith('NamiTube/'): return False
    if re.match(r'^(HTTP|SHA-|AES/|Mozilla/|UTF-8|FE[a-z]|VL\{|SAPISIDHASH|PL[0-9A-Za-z_-]{20,}$)', sk): return False
    if not re.search(r'[a-zà-ÿ]', text) and ' ' not in text.strip(): return False
    if re.search(r'@[\w.]+\(([^()]*,)?\s*$', before) or re.search(r'const val \w+\s*(:\s*\w+)?\s*=\s*$', before): return False
    if re.search(r'://|^(io|android|androidx|com|org)\.|^(application|audio|video|image|text)/|%[0-9ds.]|\\\\|^[a-z0-9_.:-]+$|^[A-Z0-9_]+$|^[A-Z][a-zA-Z]+-[A-Z]', sk): return False
    if re.match(r'\s*(->|==|!=|in\b|,\s*->)', after) or re.search(r'(==|!=)\s*$', before): return False
    if re.search(r'(^|[\s(,])(when|is)\s*\($', before): return False
    if NO_CTX.search(before[-60:]): return False
    if re.search(r'Log\.[dwiev]\([^()]*$', before): return False
    first = re.sub(r'^[\s{}\d•·«»\-–—(“"]+', '', sk)
    if not first: return False
    if first[0].isupper(): return True
    # lower-case start: only real phrases ("{0} songs", "no results")
    return bool(re.search(r'[a-z]{2,}\s+[a-z]{2,}', text)) or bool(re.match(r'^\{0\}\s+[a-z]{3,}', sk))

def kotlin_literal(sk):
    return '"' + sk.replace('$', '\\$') + '"'

def convert(src, i0=0, i1=None, report=None, fname='', base=0):
    """Returns src[i0:i1] with UI literals wrapped (recursively inside template expressions)."""
    seg = src[i0:i1] if i1 is not None else src[i0:]
    out, last = [], 0
    for s, e, parts in literals(seg):
        before = seg[max(0, s - 80):s]; after = seg[e:e + 12]
        sk = skeleton(parts)
        already = re.search(r'\bt[rk]\(\s*$', before)
        exprs = [v for kind, v in parts if kind == 'expr']
        if is_ui(sk, before, after) and not already:
            args = [convert(x, report=report, fname=fname) for x in exprs]
            new = 'tr(' + kotlin_literal(sk) + ''.join(', ' + a.strip() for a in args) + ')'
            if report is not None: report.append((fname, src.count('\n', 0, base + i0 + s) + 1, sk))
        else:
            # keep the literal, but still look inside its template expressions
            new = seg[s:e]
            if any('"' in x for x in exprs):
                # rebuilt with ${…} everywhere (same meaning as $name), so literals inside the expressions get wrapped too
                new = '"' + ''.join(v if kind == 'lit' else '${' + convert(v, report=report, fname=fname) + '}' for kind, v in parts) + '"'
        out.append(seg[last:s]); out.append(new); last = e
    out.append(seg[last:])
    return ''.join(out)

def keys_of(files):
    keys = []
    for f in files:
        src = open(f, encoding='utf-8').read()
        for m in re.finditer(r'\bt[rk]\(\s*"', src):
            end, parts = parse_string(src, m.end() - 1)
            if all(k == 'lit' for k, _ in parts):
                k = json.loads('"' + ''.join(v for _, v in parts).replace('\\$', '$') + '"')
                if k not in keys: keys.append(k)
    return keys

def main():
    mode, files = sys.argv[1], sys.argv[2:]
    if mode == 'check':
        import glob, os
        root = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', 'app', 'src', 'main')
        keys = set(keys_of(glob.glob(os.path.join(root, 'kotlin', '**', '*.kt'), recursive=True)))
        # theme categories come from the repositories' index.json and are translated when shown (tr(category)), so no tr("…") names
        # them; these are the ones the NamiTube skins repository uses, plus common ones other repositories may use
        keys |= {'Action', 'Animals', 'Art', 'Cars', 'Colours', 'Countries', 'Fantasy', 'Films', 'Games', 'Landscape', 'Retro', 'Anime', 'Music', 'Shows', 'Software', 'Space', 'Sport', 'Other'}
        problems = 0
        for f in sorted(glob.glob(os.path.join(root, 'assets', 'i18n', '*.json'))):
            d = json.load(open(f, encoding='utf-8'))
            bad = [k for k, v in d.items() if sorted(re.findall(r'\{\d+\}', k)) != sorted(re.findall(r'\{\d+\}', v))]
            missing = sorted(k for k in keys if k not in d and re.search(r'[A-Za-z]{2}', k))
            print(f'{os.path.basename(f)}: {len(d)} entries, {len(missing)} not translated (shown in English), {len(set(d) - keys)} unused, {len(bad)} placeholder mismatches')
            for k in missing: print('   missing:', json.dumps(k, ensure_ascii=False))
            for k in sorted(set(d) - keys): print('   unused: ', json.dumps(k, ensure_ascii=False))
            for k in bad: print('   placeholders:', json.dumps(k, ensure_ascii=False))
            problems += len(missing) + len(bad)   # unused keys only warn
        sys.exit(1 if problems else 0)   # non-zero for CI
    if mode == 'collect':
        keys = []
        for f in files:
            src = open(f, encoding='utf-8').read()
            for m in re.finditer(r'\bt[rk]\(\s*"', src):
                end, parts = parse_string(src, m.end() - 1)
                if all(k == 'lit' for k, _ in parts):
                    k = json.loads('"' + ''.join(v for _, v in parts).replace('\\$', '$') + '"')
                    if k not in keys: keys.append(k)
        print(json.dumps(keys, ensure_ascii=False, indent=1)); return
    for f in files:
        src = open(f, encoding='utf-8').read()
        rep = []
        new = convert(src, report=rep, fname=f)
        if mode == 'report':
            for fn, line, sk in rep: print(f'{fn}:{line}: {sk}')
        elif mode == 'apply' and new != src:
            if 'package io.github.dhiegosilva.namitube\n' not in new and '\nimport io.github.dhiegosilva.namitube.tr\n' not in new:
                new = re.sub(r'^(package [^\n]+\n)', r'\1\nimport io.github.dhiegosilva.namitube.tr\n', new, count=1)
            open(f, 'w', encoding='utf-8').write(new)
            print(f'{f}: {len(rep)} strings')

if __name__ == '__main__':
    main()
