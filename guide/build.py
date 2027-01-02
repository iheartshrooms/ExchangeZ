#!/usr/bin/env python3
"""Builds the ExchangeZ guide into a static website.

Usage: python3 guide/build.py [output folder, default _site]

Needs the Python "markdown" package (pip install markdown). Each .md page in this
folder becomes an .html page with the same name, sharing one header and sidebar.
"""

import html
import re
import shutil
import sys
from pathlib import Path

import markdown

GUIDE = Path(__file__).resolve().parent
REPO = GUIDE.parent
LOGO = REPO / "desktop" / "package" / "branding" / "exchangez-wordmark.png"

# sidebar order; pages not listed here are left out of the site
PAGES = [
    "index",
    "getting-started",
    "practice",
    "buying",
    "selling",
    "swaps",
    "alerts",
    "payment-methods",
    "fees",
    "safety",
    "disputes",
    "faq",
    "glossary",
    "arbitrators",
    "headless",
    "privacy",
    "terms",
]

CSS = """
:root {
  --bg: #ffffff; --text: #1d2433; --muted: #5b6478; --line: #dfe4ec;
  --side: #f5f7fb; --link: #2456c7; --code: #f0f2f6; --note: #fff7e0; --note-line: #e6c35c;
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #14171d; --text: #e6e9ef; --muted: #a2aabb; --line: #2c323d;
    --side: #1b1f27; --link: #8fb0ff; --code: #232833; --note: #2d2816; --note-line: #8a7330;
  }
}
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--text);
  font: 17px/1.6 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; }
a { color: var(--link); }
header { display: flex; align-items: center; gap: 16px; padding: 12px 24px;
  background: #2456c7; }
header img { height: 40px; }
header a.home { display: flex; }
header .tag { color: #dfe7ff; font-size: 15px; }
.layout { display: flex; max-width: 1200px; margin: 0 auto; }
nav { flex: 0 0 230px; padding: 24px 16px; background: var(--side);
  border-right: 1px solid var(--line); min-height: calc(100vh - 64px); }
nav ul { list-style: none; margin: 0; padding: 0; }
nav li a { display: block; padding: 6px 10px; border-radius: 8px; color: var(--text);
  text-decoration: none; }
nav li a:hover { background: var(--line); }
nav li a.current { background: var(--link); color: #fff; }
main { flex: 1; min-width: 0; padding: 24px 40px 64px; }
main img { max-width: 100%; height: auto; border: 1px solid var(--line); border-radius: 8px; }
h1 { font-size: 32px; line-height: 1.25; margin-top: 8px; }
h2 { margin-top: 36px; padding-top: 8px; border-top: 1px solid var(--line); }
table { border-collapse: collapse; width: 100%; margin: 16px 0; font-size: 15px; }
th, td { border: 1px solid var(--line); padding: 8px 10px; text-align: left; vertical-align: top; }
th { background: var(--side); }
code { background: var(--code); padding: 1px 5px; border-radius: 4px; font-size: 90%; }
pre { background: var(--code); padding: 12px; border-radius: 8px; overflow-x: auto; }
pre code { padding: 0; }
blockquote { margin: 16px 0; padding: 10px 16px; background: var(--note);
  border-left: 4px solid var(--note-line); border-radius: 6px; }
footer { color: var(--muted); font-size: 14px; margin-top: 48px; border-top: 1px solid var(--line);
  padding-top: 12px; }
@media (max-width: 800px) {
  .layout { flex-direction: column; }
  nav { min-height: 0; border-right: none; border-bottom: 1px solid var(--line); }
  nav ul { display: flex; flex-wrap: wrap; gap: 4px; }
  main { padding: 16px 18px 48px; }
}
"""

TEMPLATE = """<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title} - ExchangeZ guide</title>
<link rel="stylesheet" href="style.css">
</head>
<body>
<header>
<a class="home" href="index.html"><img src="images/exchangez-wordmark.png" alt="ExchangeZ"></a>
<span class="tag">Guide</span>
</header>
<div class="layout">
<nav><ul>
{nav}
</ul></nav>
<main>
{body}
<footer>ExchangeZ is free, open-source software.
<a href="https://github.com/iheartshrooms/ExchangeZ">Source code</a> &middot;
<a href="https://github.com/iheartshrooms/ExchangeZ/issues">Report a problem</a> &middot;
<a href="https://github.com/iheartshrooms/ExchangeZ/edit/master/guide/{name}.md">Improve this page</a></footer>
</main>
</div>
</body>
</html>
"""


def page_title(text, name):
    match = re.search(r"^# (.+)$", text, re.MULTILINE)
    return match.group(1).strip() if match else name


def to_html(text):
    # links between pages point at the built .html files, keeping any #section
    text = re.sub(r"\]\(([a-z0-9-]+)\.md(#[^)]*)?\)", lambda m: "](" + m.group(1) + ".html" + (m.group(2) or "") + ")", text)
    return markdown.markdown(text, extensions=["tables", "toc", "sane_lists"],
                             extension_configs={"toc": {"permalink": False}})


def build(out):
    if out.exists():
        shutil.rmtree(out)
    (out / "images").mkdir(parents=True)

    sources = {name: (GUIDE / (name + ".md")).read_text(encoding="utf-8") for name in PAGES}
    titles = {name: page_title(text, name) for name, text in sources.items()}
    for name, text in sources.items():
        nav = "\n".join('<li><a href="{0}.html"{1}>{2}</a></li>'.format(
            other, ' class="current"' if other == name else "",
            html.escape("Home" if other == "index" else titles[other])) for other in PAGES)
        page = TEMPLATE.format(title=html.escape(titles[name]), nav=nav, body=to_html(text), name=name)
        (out / (name + ".html")).write_text(page, encoding="utf-8")

    for image in (GUIDE / "images").iterdir():
        shutil.copy(image, out / "images" / image.name)
    shutil.copy(LOGO, out / "images" / LOGO.name)
    (out / "style.css").write_text(CSS.lstrip(), encoding="utf-8")
    (out / ".nojekyll").write_text("", encoding="utf-8")
    check_links(out)


def check_links(out):
    # fail the build on a link to a missing page, section or image, so broken links never get published
    pages = {p.name: p.read_text(encoding="utf-8") for p in out.glob("*.html")}
    problems = []
    for name, text in pages.items():
        for target in re.findall(r'(?:href|src)="([^"]+)"', text):
            if re.match(r"[a-z]+:", target) or target.startswith("#") and target == "#":
                continue
            path, _, anchor = target.partition("#")
            path = path or name
            if not (out / path).exists():
                problems.append(name + ": missing " + target)
            elif anchor and path.endswith(".html") and 'id="' + anchor + '"' not in pages.get(path, ""):
                problems.append(name + ": missing section " + target)
    if problems:
        sys.exit("broken links:\n" + "\n".join(problems))


if __name__ == "__main__":
    build(Path(sys.argv[1] if len(sys.argv) > 1 else "_site").resolve())
