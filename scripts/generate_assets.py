#!/usr/bin/env python3
"""Regenerate DangoLabs procedural SVG branding without external dependencies."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "assets" / "svg"
OUT.mkdir(parents=True, exist_ok=True)

LOGO = '''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108">
<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1"><stop stop-color="#ffb86b"/><stop offset="1" stop-color="#ff7a59"/></linearGradient></defs>
<rect width="108" height="108" rx="26" fill="#171b24"/>
<path d="M54 18v63" stroke="#e8edf7" stroke-width="5" stroke-linecap="round"/>
<circle cx="38" cy="39" r="17" fill="url(#g)"/><circle cx="70" cy="39" r="17" fill="#ff9a62"/>
<circle cx="38" cy="39" r="5" fill="#fff2df"/><circle cx="70" cy="39" r="5" fill="#fff2df"/>
<path d="M31 66h46l-7 19H38z" fill="#72d6b2"/><path d="M38 72h32" stroke="#174b43" stroke-width="4" stroke-linecap="round"/>
</svg>'''

SPLASH = '''<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1080 1080">
<rect width="1080" height="1080" fill="#11141c"/>
<circle cx="540" cy="470" r="300" fill="#171b24" stroke="#282e3d" stroke-width="3"/>
<g transform="translate(276 206) scale(4.9)">''' + LOGO.split('>', 1)[1].rsplit('</svg>', 1)[0] + '''</g>
<text x="540" y="875" fill="#e8edf7" text-anchor="middle" font-family="monospace" font-size="70" font-weight="700">DangoLabs</text>
</svg>'''

for name, content in {"dangolabs-logo.svg": LOGO, "dangolabs-splash.svg": SPLASH}.items():
    (OUT / name).write_text(content, encoding="utf-8")
print(f"Generated SVG assets in {OUT}")
