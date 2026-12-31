"""Bundle the interactive desktop demo after running the Gradle render task."""
import base64
from pathlib import Path
import re

HERE = Path(__file__).resolve().parent
BUILD = HERE.parents[1] / ".build"


def embed(match):
    image = BUILD / "desktop" / match[1]
    if not image.is_file():
        raise SystemExit(f"Missing {image.name}. Run the desktop render task first.")
    return "data:image/png;base64," + base64.b64encode(image.read_bytes()).decode("ascii")


if __name__ == "__main__":
    source = (HERE / "demo.html").read_text(encoding="utf-8")
    html = re.sub(r"\.\./\.\./\.build/desktop/([\w-]+\.png)", embed, source)
    target = BUILD / "Voron-panel.html"
    target.write_text(html, encoding="utf-8")
    print(target)
