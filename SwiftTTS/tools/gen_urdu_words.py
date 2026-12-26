#!/usr/bin/env python3
# Builds app/src/main/java/com/wajeeh/swifttts/UrduWordData.java from tools/urdu_words.txt
# Usage (from the project root):  python3 tools/gen_urdu_words.py
import re, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'tools', 'urdu_words.txt')
OUT = os.path.join(ROOT, 'app/src/main/java/com/wajeeh/swifttts/UrduWordData.java')
ROUTER = os.path.join(ROOT, 'app/src/main/java/com/wajeeh/swifttts/ScriptRouter.java')
ARABIC_JAVA = os.path.join(ROOT, 'app/src/main/java/com/wajeeh/swifttts/UrduArabic.java')

def is_mark(c):
    o = ord(c)
    return (0x064B <= o <= 0x065F) or o == 0x0670 or (0x06D6 <= o <= 0x06DC) or (0x06DF <= o <= 0x06E4) \
        or o in (0x06E7, 0x06E8) or (0x06EA <= o <= 0x06ED)

MAP = {0x0671: 0x0627, 0x0623: 0x0627, 0x0625: 0x0627, 0x0643: 0x06A9, 0x064A: 0x06CC, 0x0649: 0x06CC,
       0x0647: 0x06C1, 0x0629: 0x06C1, 0x06C2: 0x06C1, 0x06C0: 0x06C1, 0x06C3: 0x06C1, 0x06D3: 0x06D2}

def key(w):
    """MUST stay identical to UrduWords.key() in Java."""
    out = []
    for c in w:
        o = ord(c)
        if is_mark(c) or o in (0x0640, 0x200C, 0x200D, 0x200E, 0x200F, 0xFEFF):
            continue
        if not c.isalpha():
            continue
        out.append(chr(MAP.get(o, o)))
    return ''.join(out)

def parse():
    sections = {}
    cur = None
    for line in open(SRC, encoding='utf-8'):
        line = line.strip()
        if not line or line.startswith('#'):
            continue
        m = re.fullmatch(r'\[(\w+)\]', line)
        if m:
            cur = m.group(1); sections.setdefault(cur, []); continue
        sections[cur].extend(line.split())
    return sections

def aa_forms(w):
    # masculine -aa / -ah words: larka -> larke, larki, larkiyan, larkon
    if w and w[-1] in 'اہ' and len(w) >= 3:
        s = w[:-1]
        return [w, s + 'ے', s + 'ی', s + 'یاں', s + 'یں', s + 'وں']
    return [w]

END_V = ['', 'نا', 'نے', 'نی', 'تا', 'تی', 'تے', 'تیں']
def verb_forms(s):
    if len(s) < 1:
        return []
    f = []
    last = s[-1]
    if last == 'ے':
        return [s]
    if last == 'ا':
        f += [s + e for e in END_V] + [s + x for x in ['یا', 'ئی', 'ئے', 'ئیں', 'ؤ', 'ؤں', 'ئیے', 'ئیو']]
    elif last == 'و':
        f += [s + e for e in END_V] + [s + x for x in ['یا', 'ئی', 'ئے', 'ئیں', 'ں']]
    elif last == 'ی':
        f += [s + e for e in END_V] + [s + x for x in ['ا', 'یے', 'یں', 'ؤں', 'جیے']]
    else:
        f += [s + e for e in END_V] + [s + x for x in ['ا', 'ی', 'ے', 'یں', 'و', 'وں', 'یے', 'ئیے']]
    f.append(s + 'کر')
    return f

def arabic_conflicts():
    """Arabic vocabulary the router already knows (undiacritised list + vowelised list): never allowed in the Urdu library."""
    words = set()
    for p, name in ((ROUTER, 'ARABIC_WORDS'), (ARABIC_JAVA, 'VOWELS')):
        t = open(p, encoding='utf-8').read()
        if name == 'ARABIC_WORDS':
            seg = t[t.index('ARABIC_WORDS = new java.util.HashSet'):]
            seg = seg[:seg.index('for (String x : w)')]
        else:
            seg = t[t.index('String[][] w = {'):]
            seg = seg[:seg.index('for (String[] p : w)')]
        for m in re.finditer(r'"((?:\\u[0-9A-Fa-f]{4})+)"', seg):
            s = re.sub(r'\\u([0-9A-Fa-f]{4})', lambda x: chr(int(x.group(1), 16)), m.group(1))
            words.add(key(s))
    return words

def main():
    sec = parse()
    words = []
    for name, lst in sec.items():
        for w in lst:
            if name == 'AA':
                words.extend(aa_forms(w))
            elif name == 'VERB':
                words.extend(verb_forms(w))
            else:
                words.append(w)
    conflicts = arabic_conflicts()
    seen = set(); keys = []
    dropped = []
    for w in words:
        k = key(w)
        if len(k) < 1 or k in seen:
            continue
        if k in conflicts:
            dropped.append(k); continue
        seen.add(k); keys.append(k)
    keys.sort(key=lambda x: (len(x), x))
    blocks = []
    for i in range(0, len(keys), 300):
        chunk = ' '.join(keys[i:i + 300])
        blocks.append(''.join('\\u%04X' % ord(c) if ord(c) > 127 else c for c in chunk))
    with open(OUT, 'w', encoding='ascii') as f:
        f.write('package com.wajeeh.swifttts;\n\n')
        f.write('/**\n * GENERATED FILE - do not edit by hand.\n * Source: tools/urdu_words.txt   Generator: python3 tools/gen_urdu_words.py\n')
        f.write(' * %d Urdu words (diacritics removed, Urdu letter forms). Used only by UrduWords.\n */\n' % len(keys))
        f.write('final class UrduWordData {\n    private UrduWordData() { }\n\n')
        f.write('    static final String[] BLOCKS = {\n')
        for b in blocks:
            f.write('            "%s",\n' % b)
        f.write('    };\n}\n')
    print('words:', len(keys), ' blocks:', len(blocks), ' dropped (Arabic conflicts):', sorted(set(dropped)))

main()
