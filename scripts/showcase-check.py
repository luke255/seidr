#!/usr/bin/env python3
"""Checks docs/showcase.tsv and docs/pictures.tsv against the README, the website and the
pictures. It reads names and text only: nothing is played or compared.

  scripts/showcase-check.py            the pages say what the list says they do
  scripts/showcase-check.py VERSION    and it's been reviewed for VERSION (release.sh)
"""
import html
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOCS = ROOT / "docs"


def flat(text):
    return re.sub(r"\s+", " ", text)


def main():
    problems = []
    readme_raw = (ROOT / "README.md").read_text()
    site_raw = (DOCS / "index.html").read_text()
    readme = flat(readme_raw)
    # What a visitor reads: the article, without the head, styles, scripts or tags.
    body = re.sub(r"<(script|style)\b.*?</\1>", "", site_raw[site_raw.index("<body"):], flags=re.S)
    site = flat(html.unescape(re.sub(r"<[^>]+>", "", body)))
    shots = {p.stem for p in (DOCS / "screenshots").glob("*.webp")}
    clips = {p.stem for p in (DOCS / "clips").glob("*.webp")}

    lines = (DOCS / "showcase.tsv").read_text().splitlines()
    reviewed = next((l.split(":", 1)[1].strip() for l in lines if l.startswith("# Reviewed for:")), None)
    listed = set()
    for n, line in enumerate(lines, 1):
        if not line.strip() or line.startswith("#"):
            continue
        cells = [c.strip() for c in line.split("\t")]
        if len(cells) not in (4, 5):
            problems.append(f"showcase.tsv:{n}: {len(cells)} columns, not 5 (tabs between them?)")
            continue
        name, in_readme, in_site, pictures = cells[:4]
        note = cells[4] if len(cells) == 5 else ""
        if in_readme != "-" and in_readme not in readme:
            problems.append(f"{name}: README.md doesn't say \"{in_readme}\"")
        if in_site != "-" and in_site not in site:
            problems.append(f"{name}: docs/index.html doesn't say \"{in_site}\"")
        for p in [] if pictures == "-" else pictures.split():
            listed.add(p)
            if p not in shots | clips:
                problems.append(f"{name}: no picture called {p}")
        if in_readme == in_site == pictures == "-" and not note:
            problems.append(f"{name}: shown nowhere, with no reason in Notes")

    for p in sorted((shots | clips) - listed):
        problems.append(f"{p}: a picture no feature names")
    described = {}
    for n, line in enumerate((DOCS / "pictures.tsv").read_text().splitlines(), 1):
        if not line.strip() or line.startswith("#"):
            continue
        name, _, shows = line.partition("\t")
        if not shows.strip() or name in described:
            problems.append(f"pictures.tsv:{n}: needs a name, a tab and what it shows, once each")
        described[name] = shows
    for p in sorted((shots | clips) - described.keys()):
        problems.append(f"{p}: docs/pictures.tsv doesn't say what it shows")
    for p in sorted(described.keys() - (shots | clips)):
        problems.append(f"docs/pictures.tsv: no picture called {p}")
    for clip in sorted(clips):
        if f"clips/{clip}.mp4" not in site_raw:
            problems.append(f"{clip}: a clip the website doesn't show")
        for ext in (".mp4", ".av1.mp4"):
            if not (DOCS / "clips" / (clip + ext)).is_file():
                problems.append(f"docs/clips/{clip}{ext} is missing")
    # A still's description is kept in two places.
    alts = dict(re.findall(r'<img src="docs/screenshots/([^"]+)"[^>]*alt="([^"]*)"', readme_raw))
    order = dict(l.split("\t", 1) for l in (DOCS / "screenshots/order.tsv").read_text().splitlines() if "\t" in l and l[0] != "#")
    for f, alt in alts.items():
        if order.get(f) != alt:
            problems.append(f"{f}: its alt text differs between README.md and order.tsv")

    if len(sys.argv) > 1 and reviewed != sys.argv[1]:
        problems.append(f"reviewed for {reviewed}, not {sys.argv[1]}: go through docs/showcase.tsv (its top says how)")

    for p in problems:
        print("showcase:", p, file=sys.stderr)
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
