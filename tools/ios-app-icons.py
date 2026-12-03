#!/usr/bin/env python3
"""Offline iOS launcher contract: python3 tools/ios-app-icons.py.
Regenerate from production Android artwork with --generate (requires existing Pillow).
No network, Xcode, signing, or dependency installation is performed.
"""
import argparse
import json
from pathlib import Path
import re
import struct
import zlib

ROOT = Path(__file__).resolve().parents[1]
CATALOG = Path("ios-shell/ZeehoCouiApp/Assets.xcassets")
FOREGROUND = Path("app-shell/webnext/src/main/res/drawable-nodpi/ic_launcher_foreground.webp")
BACKGROUND = Path("app-shell/webnext/src/main/res/drawable/ic_launcher_background.xml")


def slots():
    result = []
    for idiom, sizes in (("iphone", ((20, (2, 3)), (29, (2, 3)), (40, (2, 3)), (60, (2, 3)))),
                         ("ipad", ((20, (1, 2)), (29, (1, 2)), (40, (1, 2)), (76, (1, 2)), (83.5, (2,)))),
                         ("ios-marketing", ((1024, (1,)),))):
        for size, scales in sizes:
            for scale in scales:
                pixels = int(size * scale)
                result.append(dict(idiom=idiom, size=f"{size}x{size}", scale=f"{scale}x",
                                   filename=f"AppIcon-{pixels}.png"))
    return result


def open_step(text):
    # Parse object relationships, rather than accepting a resource name in a comment.
    tokens = re.findall(r'/\*.*?\*/|//[^\n]*|"(?:\\.|[^"\\])*"|[{}()=;,]|[^\s{}()=;,]+', text, re.S)
    tokens = [t for t in tokens if not t.startswith(("/*", "//"))]
    position = 0

    def take(expected=None):
        nonlocal position
        token = tokens[position]
        position += 1
        if expected is not None:
            assert token == expected, f"Expected {expected}, got {token}"
        return json.loads(token) if token.startswith('"') else token

    def value():
        if tokens[position] == "{":
            take("{")
            result = {}
            while tokens[position] != "}":
                key = take()
                take("=")
                assert key not in result, f"Duplicate project key: {key}"
                result[key] = value()
                take(";")
            take("}")
            return result
        if tokens[position] == "(":
            take("(")
            result = []
            while tokens[position] != ")":
                result.append(value())
                if tokens[position] != ")":
                    take(",")
            take(")")
            return result
        return take()

    result = value()
    assert position == len(tokens), "Trailing project data"
    return result


def check_png(file, pixels):
    data = file.read_bytes()
    assert data[:8] == b"\x89PNG\r\n\x1a\n", f"Not PNG: {file}"
    offset, image_data, header, ended = 8, bytearray(), None, False
    while offset < len(data):
        length = struct.unpack_from(">I", data, offset)[0]
        kind = data[offset + 4:offset + 8]
        payload = data[offset + 8:offset + 8 + length]
        checksum = struct.unpack_from(">I", data, offset + 8 + length)[0]
        assert zlib.crc32(kind + payload) == checksum, f"Invalid PNG CRC: {file}"
        if kind == b"IHDR":
            header = struct.unpack(">IIBBBBB", payload)
        if kind == b"IDAT":
            image_data.extend(payload)
        assert kind != b"tRNS", f"App icon must be opaque: {file}"
        offset += length + 12
        if kind == b"IEND":
            ended = True
            break
    assert ended and offset == len(data), f"Incomplete PNG: {file}"
    assert header == (pixels, pixels, 8, 2, 0, 0, 0), f"Expected opaque {pixels}px RGB PNG: {file}"
    decoded = zlib.decompress(image_data)
    stride = pixels * 3 + 1
    assert len(decoded) == stride * pixels, f"Invalid pixel data: {file}"
    assert all(decoded[row * stride] <= 4 for row in range(pixels)), f"Invalid PNG filter: {file}"


def check(root):
    catalog = root / CATALOG
    contents = catalog / "AppIcon.appiconset/Contents.json"
    assert contents.is_file(), "Missing iOS AppIcon asset catalog"
    assert json.loads((catalog / "Contents.json").read_text())["info"]["version"] == 1
    actual = json.loads(contents.read_text())
    expected = slots()
    assert actual["images"] == expected, "Incomplete iPhone/iPad/marketing icon slots"
    for entry in expected:
        check_png(contents.parent / entry["filename"], int(float(entry["size"].split("x")[0]) * int(entry["scale"][0])))

    project = open_step((root / "ios-shell/ZeehoCouiApp.xcodeproj/project.pbxproj").read_text())
    objects = project["objects"]
    targets = [objects[t] for t in objects[project["rootObject"]]["targets"]]
    host = next(t for t in targets if t.get("name") == "ZeehoCouiApp")
    assert host["productType"] == "com.apple.product-type.application"
    parents = {child: key for key, obj in objects.items() if obj.get("isa") == "PBXGroup" for child in obj["children"]}

    def project_path(ref):
        obj = objects[ref]
        assert obj.get("sourceTree", "<group>") == "<group>", f"Unsupported source tree: {ref}"
        prefix = project_path(parents[ref]) if ref in parents else Path("ios-shell")
        return prefix / obj.get("path", "")

    resources = [objects[ref] for ref in host["buildPhases"] if objects[ref]["isa"] == "PBXResourcesBuildPhase"]
    asset_refs = [objects[objects[ref]["fileRef"]] for phase in resources for ref in phase["files"]
                  if project_path(objects[ref]["fileRef"]) == CATALOG]
    assert len(asset_refs) == 1, "Assets.xcassets must be in the main application target Resources exactly once"
    assert asset_refs[0]["lastKnownFileType"] == "folder.assetcatalog", "Catalog must compile with actool"

    def config_settings(file, seen=None):
        seen = set() if seen is None else seen
        assert file not in seen, "Cyclic xcconfig include"
        seen.add(file)
        settings = {}
        for line in file.read_text().splitlines():
            include = re.match(r'\s*#include(\?)?\s+"([^"]+)"', line)
            if include:
                target = file.parent / include[2]
                if not include[1] or target.exists():
                    settings.update(config_settings(target, seen))
                continue
            match = re.match(r"\s*(\w+)\s*=\s*(.*?)\s*(?://.*)?$", line)
            if match:
                settings[match[1]] = match[2].strip('"')
        seen.remove(file)
        return settings

    configs = [objects[ref] for ref in objects[host["buildConfigurationList"]]["buildConfigurations"]]
    assert {c["name"] for c in configs} == {"Debug", "Release"}
    for config in configs:
        settings = config_settings(root / project_path(config["baseConfigurationReference"]))
        settings.update(config["buildSettings"])
        assert settings.get("ASSETCATALOG_COMPILER_APPICON_NAME") == "AppIcon", f"{config['name']} must select AppIcon"
    print(f"PASS: {len(expected)} iPhone/iPad/marketing slots; opaque PNGs; main target Resources; Debug/Release AppIcon")


def self_test(root):
    """Mutate isolated fixtures only; prove each launcher failure stays detectable."""
    import shutil
    import subprocess
    import sys
    import tempfile

    def rejected(name, mutate, message, copy_catalog=True):
        with tempfile.TemporaryDirectory(prefix="ios-icon-contract-") as directory:
            fixture = Path(directory)
            for relative in ("ios-shell/Configuration", "ios-shell/ZeehoCouiApp.xcodeproj"):
                shutil.copytree(root / relative, fixture / relative)
            if copy_catalog:
                shutil.copytree(root / CATALOG, fixture / CATALOG)
            mutate(fixture)
            result = subprocess.run([sys.executable, "-S", str(Path(__file__).resolve()), "--root", str(fixture)],
                                    capture_output=True, text=True)
            assert result.returncode != 0 and message in result.stderr, f"{name} escaped detection: {result.stderr}"
            print(f"PASS negative fixture: {name}")

    def replace(root, relative, before, after):
        file = root / relative
        text = file.read_text()
        assert before in text, f"Mutation did not apply: {relative}"
        file.write_text(text.replace(before, after, 1))

    rejected("missing catalog", lambda _: None, "Missing iOS AppIcon asset catalog", copy_catalog=False)
    rejected("catalog disconnected from main Resources", lambda fixture: replace(
        fixture, "ios-shell/ZeehoCouiApp.xcodeproj/project.pbxproj",
        "files = (C10000000000000000000004 /* Assets.xcassets in Resources */, ", "files = ("),
        "Assets.xcassets must be in the main application target Resources exactly once")
    rejected("missing AppIcon build setting", lambda fixture: replace(
        fixture, "ios-shell/Configuration/Base.xcconfig", "ASSETCATALOG_COMPILER_APPICON_NAME = AppIcon", ""),
        "must select AppIcon")
    rejected("wrong icon slot", lambda fixture: replace(
        fixture, str(CATALOG / "AppIcon.appiconset/Contents.json"), '"ios-marketing"', '"iphone"'),
        "Incomplete iPhone/iPad/marketing icon slots")
    rejected("wrong PNG dimensions", lambda fixture: (
        fixture / CATALOG / "AppIcon.appiconset/AppIcon-180.png").write_bytes((
        fixture / CATALOG / "AppIcon.appiconset/AppIcon-120.png").read_bytes()),
        "Expected opaque 180px RGB PNG")

    def alpha_icon(fixture):
        def chunk(kind, data):
            return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
        png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 40, 40, 8, 6, 0, 0, 0))
        png += chunk(b"IDAT", zlib.compress((b"\x00" + b"\xff\xff\xff\x80" * 40) * 40)) + chunk(b"IEND", b"")
        (fixture / CATALOG / "AppIcon.appiconset/AppIcon-40.png").write_bytes(png)
    rejected("transparent PNG", alpha_icon, "Expected opaque 40px RGB PNG")


def generate(root):
    # Pillow is only needed to regenerate committed images; checking uses stdlib only.
    from PIL import Image, ImageDraw
    import xml.etree.ElementTree as ET
    ns = "{http://schemas.android.com/apk/res/android}"
    vector = ET.parse(root / BACKGROUND).getroot()
    width = float(vector.attrib[ns + "viewportWidth"])
    height = float(vector.attrib[ns + "viewportHeight"])
    image = Image.new("RGB", (1024, 1024))
    draw = ImageDraw.Draw(image)
    for shape in vector:
        # Production background uses only M/L/h/v/l/z polygons. Fail on new syntax.
        data = shape.attrib[ns + "pathData"]
        tokens = re.findall(r"[A-Za-z]|-?\d+(?:\.\d+)?", data)
        assert re.sub(r"[\s,]", "", data) == "".join(tokens), "Unsupported vector path syntax"
        points, position, x, y = [], 0, 0.0, 0.0
        while position < len(tokens):
            command = tokens[position]
            position += 1
            if command in ("M", "L", "l"):
                dx, dy = float(tokens[position]), float(tokens[position + 1])
                position += 2
                x, y = (dx, dy) if command in ("M", "L") else (x + dx, y + dy)
            elif command in ("h", "v"):
                delta = float(tokens[position])
                position += 1
                x, y = (x + delta, y) if command == "h" else (x, y + delta)
            elif command == "z":
                continue
            else:
                raise AssertionError(f"Unsupported vector command: {command}")
            points.append((round(x * 1024 / width), round(y * 1024 / height)))
        draw.polygon(points, fill=shape.attrib[ns + "fillColor"])
    foreground = Image.open(root / FOREGROUND).convert("RGBA")
    # Android's adaptive layer already includes transparent mask/motion padding.
    # Fit the visible brand artwork once: 68% width leaves 16% on each side,
    # with its short height well clear of the iOS system-rounded corners.
    artwork_bounds = foreground.getchannel("A").getbbox()
    assert artwork_bounds is not None, "Android foreground has no visible artwork"
    foreground = foreground.crop(artwork_bounds)
    artwork_width = round(1024 * 0.68)
    artwork_height = round(artwork_width * foreground.height / foreground.width)
    foreground = foreground.resize((artwork_width, artwork_height), Image.Resampling.LANCZOS)
    offset = ((1024 - artwork_width) // 2, (1024 - artwork_height) // 2)
    image.paste(foreground, offset, foreground)
    catalog = root / CATALOG
    appicon = catalog / "AppIcon.appiconset"
    appicon.mkdir(parents=True, exist_ok=True)
    info = {"version": 1, "author": "xcode"}
    (catalog / "Contents.json").write_text(json.dumps({"info": info}, indent=2) + "\n")
    (appicon / "Contents.json").write_text(json.dumps({"images": slots(), "info": info}, indent=2) + "\n")
    for pixels in sorted({int(float(e["size"].split("x")[0]) * int(e["scale"][0])) for e in slots()}):
        image.resize((pixels, pixels), Image.Resampling.LANCZOS).save(appicon / f"AppIcon-{pixels}.png")
    print("Generated opaque iOS icons from the production Android foreground and background")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=ROOT, help="Repository root (also accepts isolated regression fixtures)")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--generate", action="store_true")
    modes.add_argument("--self-test", action="store_true", help="Check real assets and six isolated negative fixtures")
    args = parser.parse_args()
    if args.self_test:
        check(args.root)
        self_test(args.root)
    elif args.generate:
        generate(args.root)
    else:
        check(args.root)
