"""Apply a literal translation map to Rust sources.

Usage: python3 loc/apply.py loc/map.json
map.json: {"crates/lighttouch/src/ui/setup.rs": {"English": "中文", ...}, ...}
Each key is the *unescaped* text of a Rust string literal; only whole literals match.
"""
import json, sys, pathlib

root = pathlib.Path(__file__).resolve().parent.parent
data = json.loads(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8"))
problems = []
for rel, pairs in data.items():
    path = root / rel
    text = path.read_text(encoding="utf-8")
    for en, zh in pairs.items():
        if en == zh:
            continue
        if '"' in en or '"' in zh:
            problems.append(f"{rel}: literal contains a quote: {en!r}")
            continue
        needle = '"' + en + '"'
        if needle not in text:
            if ('"' + zh + '"') not in text:
                problems.append(f"{rel}: not found: {en!r}")
            continue
        text = text.replace(needle, '"' + zh + '"')
    path.write_text(text, encoding="utf-8")
print("\n".join(problems) if problems else "applied cleanly")
