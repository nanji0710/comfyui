#!/usr/bin/env python3
"""从 design/tokens.json 生成三端令牌：

    python tools/gen_tokens.py            # 生成/覆盖
    python tools/gen_tokens.py --check    # 只校验（CI / selftest 用），过期返回 1

产物：
    comfyui-workbench/mobile/tokens.css
    android/app/src/main/java/com/nanji/comfyworkbench/ui/Tokens.kt
"""
from __future__ import annotations

import argparse
import json
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
TOKENS = ROOT / "design" / "tokens.json"
CSS_OUT = ROOT / "comfyui-workbench" / "mobile" / "tokens.css"
KT_OUT = ROOT / "android" / "app" / "src" / "main" / "java" / "com" / "nanji" / "comfyworkbench" / "ui" / "Tokens.kt"

BANNER = "/* 由 tools/gen_tokens.py 从 design/tokens.json 生成，请勿手改。 */"


def css_var(name: str) -> str:
    return "--" + name.replace("_", "-")


def pascal(name: str) -> str:
    return "".join(part[:1].upper() + part[1:] for part in name.split("_") if part)


def num(value: float) -> str:
    return f"{value:g}"


def build_css(tokens: dict) -> str:
    colors = tokens["colors"]
    typo = tokens["typography"]
    spacing = tokens["spacing"]
    radius = tokens["radius"]
    shadows = tokens["shadows"]
    glass = tokens["glass"]

    def to_css_color(value: str) -> str:
        """tokens.json 里的 8 位色是 ARGB（Compose），CSS 要转成 RRGGBBAA。"""
        hex_value = value.lstrip("#").upper()
        if len(hex_value) == 8:
            hex_value = hex_value[2:] + hex_value[:2]
        return "#" + hex_value

    def color_block(palette: dict) -> list[str]:
        return [f"  {css_var(key)}: {to_css_color(value)};" for key, value in palette.items()]

    shadow_names = {"card": "card", "float": "float", "lgInner": "lg-inner"}

    def effect_block(theme: str) -> list[str]:
        lines = []
        for key, value in shadows.items():
            lines.append(f"  --shadow-{shadow_names.get(key, key)}: {value[theme]};")
        return lines

    def type_block() -> list[str]:
        lines = []
        for name, spec in typo.items():
            lines.append(f"  --t-{name}-size: {num(spec['size'])}px;")
            lines.append(f"  --t-{name}-line: {num(spec['lineHeight'])}px;")
            lines.append(f"  --t-{name}-weight: {spec['weight']};")
        return lines

    def layout_block() -> list[str]:
        lines = [f"  --font: {tokens['fonts']['font']};", f"  --mono: {tokens['fonts']['mono']};"]
        for key, value in spacing.items():
            lines.append(f"  --space-{value}: {value}px;")
        for key, value in radius.items():
            lines.append(f"  --r-{key}: {value}px;")
        lines.append(f"  --motion-fast: {tokens['motion']['fast']}ms;")
        lines.append(f"  --motion-base: {tokens['motion']['base']}ms;")
        lines.append(f"  --lg-blur: {glass['blurPx']}px;")
        lines.append(f"  --lg-blur-soft: {glass['blurSoftPx']}px;")
        lines.append(f"  --lg-sat: {glass['saturate']};")
        for name, spec in typo.items():
            lines.append(f"  --font-{name}: {num(spec['size'])}px/{num(spec['lineHeight'])} var(--font);")
        return lines

    out: list[str] = [BANNER, ":root {", "  color-scheme: light;"]
    out += color_block(colors["light"])
    out += effect_block("light")
    out += type_block()
    out += layout_block()
    out.append("}")
    out.append("")
    out.append("@media (prefers-color-scheme: dark) {")
    out.append('  :root:not([data-theme="light"]) {')
    out.append("    color-scheme: dark;")
    out += ["  " + line for line in color_block(colors["dark"])]
    out += ["  " + line for line in effect_block("dark")]
    out.append(f"    --lg-sat: {glass['saturateDark']};")
    out.append("  }")
    out.append("}")
    out.append("")
    out.append(':root[data-theme="dark"] {')
    out.append("  color-scheme: dark;")
    out += color_block(colors["dark"])
    out += effect_block("dark")
    out.append(f"  --lg-sat: {glass['saturateDark']};")
    out.append("}")
    out.append("")
    out.append(':root[data-theme="light"] {')
    out.append("  color-scheme: light;")
    out.append("}")
    out.append("")
    return "\n".join(out)


def build_kt(tokens: dict) -> str:
    colors = tokens["colors"]
    typo = tokens["typography"]
    spacing = tokens["spacing"]
    radius = tokens["radius"]
    motion = tokens["motion"]

    lines: list[str] = [
        "package com.nanji.comfyworkbench.ui",
        "",
        "import androidx.compose.ui.graphics.Color",
        "import androidx.compose.ui.unit.dp",
        "import androidx.compose.ui.unit.sp",
        "",
        "/* 由 tools/gen_tokens.py 从 design/tokens.json 生成，请勿手改。 */",
        "",
        "internal object WbColorTokens {",
    ]
    for theme in ("Light", "Dark"):
        lines.append(f"    object {theme} {{")
        for key, value in colors[theme.lower()].items():
            hex_value = value.lstrip("#").upper()
            if len(hex_value) == 6:
                hex_value = "FF" + hex_value
            lines.append(f"        val {pascal(key)} = Color(0x{hex_value})")
        lines.append("    }")
        lines.append("")
    lines[-1] = "}"
    lines.append("")
    lines.append("internal object WbSpacing {")
    for key, value in spacing.items():
        lines.append(f"    val {pascal(key)} = {value}.dp")
    lines.append("}")
    lines.append("")
    lines.append("internal object WbRadius {")
    for key, value in radius.items():
        lines.append(f"    val {pascal(key)} = {value}.dp")
    lines.append("}")
    lines.append("")
    lines.append("internal object WbTypeTokens {")
    for name, spec in typo.items():
        lines.append(f"    val {pascal(name)}Size = {spec['size']}.sp")
        lines.append(f"    val {pascal(name)}LineHeight = {spec['lineHeight']}.sp")
        lines.append(f"    const val {pascal(name)}Weight = {spec['weight']}")
    lines.append("}")
    lines.append("")
    lines.append("internal object WbMotionTokens {")
    lines.append(f"    const val FastMs = {motion['fast']}")
    lines.append(f"    const val BaseMs = {motion['base']}")
    lines.append(f"    const val SpringDamping = {motion['springDamping']}f")
    lines.append(f"    const val SpringStiffness = {motion['springStiffness']}f")
    lines.append("}")
    lines.append("")
    return "\n".join(lines)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="只校验生成物是否最新")
    args = parser.parse_args()

    tokens = json.loads(TOKENS.read_text(encoding="utf-8"))
    expected = {CSS_OUT: build_css(tokens), KT_OUT: build_kt(tokens)}

    if args.check:
        stale = []
        for path, content in expected.items():
            if not path.is_file() or path.read_text(encoding="utf-8") != content:
                stale.append(str(path.relative_to(ROOT)))
        if stale:
            print("tokens 过期，请运行 python tools/gen_tokens.py —— " + ", ".join(stale))
            return 1
        print("tokens 一致：design/tokens.json -> tokens.css / Tokens.kt")
        return 0

    for path, content in expected.items():
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(content, encoding="utf-8", newline="\n")
        print("wrote", path.relative_to(ROOT))
    return 0


if __name__ == "__main__":
    sys.exit(main())
