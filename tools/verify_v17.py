#!/usr/bin/env python3
"""Offline verification checks for king-of-kge v1.7.0."""

from __future__ import annotations

import glob
import json
import os
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def fail(msg: str) -> None:
    print(f"FAIL: {msg}", file=sys.stderr)
    raise SystemExit(1)


def parse_android_strings(path: Path) -> dict[str, str]:
    tree = ET.parse(path)
    out: dict[str, str] = {}
    for elem in tree.getroot().findall("string"):
        name = elem.attrib.get("name", "")
        if not name:
            fail(f"{path}: <string> missing name attribute")
        if name in out:
            fail(f"{path}: duplicate string key '{name}'")
        out[name] = "".join(elem.itertext())
    return out


def check_android_strings() -> None:
    zh_path = ROOT / "android/app/src/main/res/values/strings.xml"
    en_path = ROOT / "android/app/src/main/res/values-en/strings.xml"
    zh = parse_android_strings(zh_path)
    en = parse_android_strings(en_path)
    if set(zh) != set(en):
        missing_en = sorted(set(zh) - set(en))
        missing_zh = sorted(set(en) - set(zh))
        fail(f"Android EN/ZH mismatch: missing in EN={missing_en}, missing in ZH={missing_zh}")

    used: set[str] = set()
    for p in ROOT.glob("android/app/src/main/java/**/*.java"):
        text = p.read_text(encoding="utf-8")
        used.update(re.findall(r"R\.string\.([A-Za-z0-9_]+)", text))
    missing_refs = sorted(used - set(zh))
    if missing_refs:
        fail(f"Android Java references missing R.string keys: {missing_refs}")
    print(f"OK: Android strings EN/ZH parity ({len(zh)} keys) and {len(used)} R.string references valid")


def parse_apple_strings(path: Path) -> dict[str, str]:
    out: dict[str, str] = {}
    for idx, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        stripped = line.strip()
        if not stripped or stripped.startswith("//"):
            continue
        m = re.match(r'^"([^"\\]+)"\s*=\s*"(.*)";\s*$', stripped)
        if m:
            key, val = m.group(1), m.group(2)
            if key in out:
                fail(f"{path}:{idx}: duplicate key '{key}'")
            out[key] = val
    return out


def check_apple_strings(platform: str, extra_keys: set[str]) -> None:
    zh_path = ROOT / f"{platform}/Resources/zh-Hans.lproj/Localizable.strings"
    en_path = ROOT / f"{platform}/Resources/en.lproj/Localizable.strings"
    zh = parse_apple_strings(zh_path)
    en = parse_apple_strings(en_path)
    if set(zh) != set(en):
        missing_en = sorted(set(zh) - set(en))
        missing_zh = sorted(set(en) - set(zh))
        fail(f"{platform} EN/ZH mismatch: missing in EN={missing_en}, missing in ZH={missing_zh}")

    used = set(extra_keys)
    for base in [ROOT / f"{platform}/Sources", ROOT / "shared/apple"]:
        for p in base.rglob("*.swift"):
            text = p.read_text(encoding="utf-8")
            used.update(re.findall(r'\bL(?:BG)?\("([^"]+)"', text))
    missing = sorted(used - set(zh))
    if missing:
        fail(f"{platform} Swift references missing Localizable keys: {missing}")
    print(f"OK: {platform} strings EN/ZH parity ({len(zh)} keys) and {len(used)} L/LBG keys valid")


def check_bundle_strip_and_guards() -> None:
    deploy = (ROOT / "deploy.sh").read_text(encoding="utf-8")
    if "MODEL_ONNX_DEST" in deploy or 'cp "$MODEL_ONNX_SRC"' in deploy:
        fail("deploy.sh still references bundling model ONNX into app bundles")

    gradle = (ROOT / "android/app/build.gradle").read_text(encoding="utf-8")
    if "!*onnx" not in gradle or "versionName '1.7.0'" not in gradle:
        fail("android/app/build.gradle missing !*onnx strip or 1.7.0 versionName")

    for apple_plat in ["ios", "macos"]:
        pbx = (ROOT / f"{apple_plat}/Kareoke.xcodeproj/project.pbxproj").read_text(encoding="utf-8")
        if "htdemucs.onnx" in pbx:
            fail(f"{apple_plat} project.pbxproj still bundles htdemucs.onnx")
        audio_swift = (ROOT / (f"{apple_plat}/Sources/Core/AudioFiles.swift" if apple_plat == "ios" else f"{apple_plat}/Sources/AudioFiles.swift")).read_text(encoding="utf-8")
        if "Bundle.main.url(forResource:" in audio_swift:
            fail(f"{apple_plat} AudioFiles.swift still looks up bundled htdemucs.onnx")

    mac_pbx = (ROOT / "macos/Kareoke.xcodeproj/project.pbxproj").read_text(encoding="utf-8")
    if '"-framework", IOKit' not in mac_pbx and "-framework IOKit" not in mac_pbx:
        fail("macos project.pbxproj missing -framework IOKit")

    # Mobile must NOT allow selecting Kim in UI
    ios_settings = (ROOT / "ios/Sources/UI/SettingsTabView.swift").read_text(encoding="utf-8")
    if "melBandRoformerKim" in ios_settings or "availableSpecs" in ios_settings:
        fail("iOS SettingsTabView must remain single HT-Demucs model")
    android_settings = (ROOT / "android/app/src/main/java/dev/kareoke/prototype/ui/settings/SettingsViewController.java").read_text(encoding="utf-8")
    if "kim" in android_settings.lower():
        fail("Android SettingsViewController must remain single HT-Demucs model")

    # Verify Xcode pbxproj Swift file paths resolve on disk
    for proj in ["ios", "macos"]:
        pbx = (ROOT / f"{proj}/Kareoke.xcodeproj/project.pbxproj").read_text(encoding="utf-8")
        swift_paths = set(re.findall(r'path = ([^;\s"]+\.swift);', pbx))
        for fname in sorted(swift_paths):
            matches = [p for p in (ROOT / proj).rglob(Path(fname).name) if ".build" not in p.parts]
            if not matches:
                fail(f"{proj} pbxproj references missing Swift file {fname}")

    print("OK: bundle stripping, single-model mobile guard, IOKit link, and pbxproj checks passed")


def check_swift_syntax_balance() -> None:
    paths = list((ROOT / "shared/apple").rglob("*.swift")) \
        + list((ROOT / "ios/Sources").rglob("*.swift")) \
        + list((ROOT / "ios/Tests").rglob("*.swift")) \
        + list((ROOT / "macos/Sources").rglob("*.swift"))
    for path in paths:
        text = path.read_text(encoding="utf-8")
        i = 0
        n = len(text)
        brace = paren = bracket = 0
        # Stack of states: ('code',) or ('str', interp_paren_stack)
        in_str = False
        interp_parens: list[int] = []
        in_line_comment = False
        block_comment = 0
        while i < n:
            ch = text[i]
            nxt = text[i + 1] if i + 1 < n else ""
            if in_line_comment:
                if ch == "\n":
                    in_line_comment = False
                i += 1
                continue
            if block_comment > 0:
                if ch == "/" and nxt == "*":
                    block_comment += 1
                    i += 2
                    continue
                if ch == "*" and nxt == "/":
                    block_comment -= 1
                    i += 2
                    continue
                i += 1
                continue
            if in_str and not interp_parens:
                if ch == "\\":
                    if nxt == "(":
                        interp_parens.append(paren)
                        paren += 1
                        i += 2
                        continue
                    i += 2
                    continue
                if ch == '"':
                    in_str = False
                i += 1
                continue
            if ch == "/" and nxt == "/":
                in_line_comment = True
                i += 2
                continue
            if ch == "/" and nxt == "*":
                block_comment += 1
                i += 2
                continue
            if ch == '"':
                # Note: could be nested string inside \( ... ) or start of string
                if text[i:i + 3] == '"""':
                    end_triple = text.find('"""', i + 3)
                    if end_triple == -1:
                        fail(f"{path}: unterminated multiline string")
                    i = end_triple + 3
                    continue
                # Toggle simple string only when not currently at bare string level;
                # for nested quotes inside interpolation, consume simple string eagerly.
                if interp_parens:
                    j = i + 1
                    while j < n:
                        c2 = text[j]
                        if c2 == "\\":
                            j += 2
                            continue
                        if c2 == '"':
                            j += 1
                            break
                        j += 1
                    i = j
                    continue
                in_str = True
                i += 1
                continue
            if ch == "#" and nxt == '"':
                j = i + 2
                while j < n:
                    if text[j] == '"' and (j + 1 < n and text[j + 1] == "#"):
                        j += 2
                        break
                    j += 1
                i = j
                continue
            if ch == "{":
                brace += 1
            elif ch == "}":
                brace -= 1
            elif ch == "(":
                paren += 1
            elif ch == ")":
                paren -= 1
                if interp_parens and paren == interp_parens[-1]:
                    interp_parens.pop()
            elif ch == "[":
                bracket += 1
            elif ch == "]":
                bracket -= 1
            if brace < 0 or paren < 0 or bracket < 0:
                fail(f"{path}: negative delimiter balance at char {i}: ({brace}, {paren}, {bracket})")
            i += 1
        if brace != 0 or paren != 0 or bracket != 0 or in_str or interp_parens:
            fail(f"{path}: unbalanced delimiters braces={brace} parens={paren} brackets={bracket} in_str={in_str}")
    print(f"OK: balanced delimiters across {len(paths)} Swift files")


def snake_to_camel(name: str) -> str:
    parts = name.split("_")
    return parts[0] + "".join(p.capitalize() for p in parts[1:])


def check_windows_parity() -> None:
    zh_path = ROOT / "windows/src/i18n/zh-Hans.json"
    en_path = ROOT / "windows/src/i18n/en.json"
    zh = json.loads(zh_path.read_text(encoding="utf-8"))
    en = json.loads(en_path.read_text(encoding="utf-8"))

    if set(zh) != set(en):
        missing_en = sorted(set(zh) - set(en))
        missing_zh = sorted(set(en) - set(zh))
        fail(f"Windows EN/ZH mismatch: missing in EN={missing_en}, missing in ZH={missing_zh}")

    for k in zh:
        if not str(zh[k]).strip() or not str(en[k]).strip():
            fail(f"Windows i18n empty value for key '{k}'")

    used_keys: set[str] = set()
    for p in list((ROOT / "windows/src").rglob("*.ts")) + list((ROOT / "windows/src").rglob("*.tsx")):
        text = p.read_text(encoding="utf-8")
        used_keys.update(re.findall(r'\bt\(\s*"([A-Za-z0-9_.]+)"', text))
    for p in (ROOT / "windows/src-tauri/src").rglob("*.rs"):
        text = p.read_text(encoding="utf-8")
        used_keys.update(re.findall(r'emit_toast_key(?:_params)?\(\s*"([A-Za-z0-9_.]+)"', text))

    missing_keys = sorted(used_keys - set(zh))
    if missing_keys:
        fail(f"Windows code references missing i18n keys: {missing_keys}")

    # Bundle strip & persistence guards
    tauri_conf = json.loads((ROOT / "windows/src-tauri/tauri.conf.json").read_text(encoding="utf-8"))
    resources = tauri_conf.get("bundle", {}).get("resources", {})
    if ".onnx" in json.dumps(resources).lower():
        fail("windows/src-tauri/tauri.conf.json bundles an .onnx file")
    build_ps1 = (ROOT / "windows/build.ps1").read_text(encoding="utf-8")
    if "*.onnx" not in build_ps1:
        fail("windows/build.ps1 missing *.onnx bundle exclusion guard")
    platform_rs = (ROOT / "windows/src-tauri/kareoke-core/src/platform.rs").read_text(encoding="utf-8")
    if '"KingOfKge"' not in platform_rs or '"Models"' not in platform_rs:
        fail("platform.rs missing persistent KingOfKge/Models directory")

    model_rs = (ROOT / "windows/src-tauri/kareoke-core/src/model_manager.rs").read_text(encoding="utf-8")
    if '"ht-demucs"' not in model_rs or '"mel-band-roformer-kim"' not in model_rs:
        fail("model_manager.rs missing desktop HT-Demucs / Kim model IDs")

    # Command contract verification: commands.rs <-> lib.rs generate_handler <-> client.ts invoke
    commands_src = (ROOT / "windows/src-tauri/src/commands.rs").read_text(encoding="utf-8")
    cmd_defs: dict[str, set[str]] = {}
    for m in re.finditer(
        r"#\[tauri::command\]\s*pub\s+(?:async\s+)?fn\s+([a-z0-9_]+)\s*\((.*?)\)",
        commands_src,
        re.S,
    ):
        fn_name = m.group(1)
        params_raw = m.group(2)
        expected_args: set[str] = set()
        for param in params_raw.split(","):
            param = param.strip()
            if not param or ":" not in param:
                continue
            pname = param.split(":", 1)[0].strip()
            ptype = param.split(":", 1)[1].strip()
            if ptype.startswith("State<") or pname == "state":
                continue
            expected_args.add(snake_to_camel(pname))
        cmd_defs[fn_name] = expected_args

    lib_src = (ROOT / "windows/src-tauri/src/lib.rs").read_text(encoding="utf-8")
    handler_m = re.search(r"tauri::generate_handler!\[(.*?)\]", lib_src, re.S)
    if not handler_m:
        fail("Missing tauri::generate_handler! in windows/src-tauri/src/lib.rs")
    registered = set(re.findall(r"commands::([a-z0-9_]+)", handler_m.group(1)))
    if set(cmd_defs) != registered:
        fail(
            f"commands.rs vs generate_handler mismatch: "
            f"unregistered={sorted(set(cmd_defs) - registered)}, "
            f"missing_fn={sorted(registered - set(cmd_defs))}"
        )

    client_src = (ROOT / "windows/src/api/client.ts").read_text(encoding="utf-8")
    invoked: list[tuple[str, set[str]]] = []
    for m in re.finditer(
        r'invoke(?:<[^>]+>)?\(\s*"([a-z0-9_]+)"(?:\s*,\s*\{([^}]*)\})?\s*\)',
        client_src,
        re.S,
    ):
        cmd_name = m.group(1)
        args_blob = m.group(2) or ""
        passed = set(re.findall(r"([A-Za-z0-9_]+)\s*(?::|,|$)", args_blob))
        invoked.append((cmd_name, passed))

    if not invoked:
        fail("No invoke() calls found in windows/src/api/client.ts")
    for cmd_name, passed in invoked:
        if cmd_name not in registered:
            fail(f"client.ts invokes unregistered command '{cmd_name}'")
        expected = cmd_defs[cmd_name]
        if passed != expected:
            fail(f"client.ts command '{cmd_name}' arg mismatch: passed={sorted(passed)}, expected={sorted(expected)}")

    practice_tsx = re.sub(r"/\*.*?\*/|//[^\n]*", "", (ROOT / "windows/src/components/PracticeView.tsx").read_text(encoding="utf-8"), flags=re.S)
    if "±5s" in practice_tsx or "+5s" in practice_tsx or "-5s" in practice_tsx:
        fail("PracticeView.tsx must not contain +-5s skip controls")

    print(
        f"OK: Windows parity verified ({len(zh)} i18n keys, {len(used_keys)} references, "
        f"{len(invoked)}/{len(cmd_defs)} Tauri commands matched 1:1)"
    )


def main() -> None:
    check_android_strings()
    check_apple_strings("ios", set())
    check_apple_strings("macos", {"model.ht.title", "model.ht.desc_mac", "model.kim.title", "model.kim.desc_mac"})
    check_bundle_strip_and_guards()
    check_swift_syntax_balance()
    check_windows_parity()
    print("ALL V1.7 OFFLINE VERIFICATION CHECKS PASSED")


if __name__ == "__main__":
    main()
