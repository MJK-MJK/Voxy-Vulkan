#!/usr/bin/env python3
"""Compile Voxy GLSL shaders to Vulkan SPIR-V.

The script mirrors the import expansion performed by Voxy's ShaderLoader,
then invokes glslang with Vulkan semantics. Original GLSL files are never
modified; generated SPIR-V is written to assets/voxy/shaders/spirv.
"""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SHADER_DIR = ROOT / "src" / "main" / "resources" / "assets" / "voxy" / "shaders"
OUT_DIR = SHADER_DIR / "spirv"
GLSL_OUT_DIR = SHADER_DIR / "vulkan"
TMP_DIR = ROOT / ".analysis" / "spirv-tmp"
MANIFEST = ROOT / "tools" / "shader_variants.json"

IMPORT_RE = re.compile(r"^\s*#import\s*<(?P<ns>[^:>]+):(?P<path>[^>]+)>\s*$")
LOCATION_UNIFORM_RE = re.compile(
    r"^\s*layout\s*\(\s*location\s*=\s*[^)]*\)\s*uniform\s+(?P<decl>[^;]+);\s*$"
)
DRAW_PARAMETER_RE = re.compile(r"\bgl_(BaseInstance|BaseVertex|DrawID|BaseInstanceARB|DrawIDARB)\b")


def read_lines(shader_id: str) -> list[str]:
    if ":" in shader_id:
        _, shader_id = shader_id.split(":", 1)
    path = SHADER_DIR / shader_id
    if not path.exists():
        path = SHADER_DIR / (shader_id + ".glsl")
    if not path.exists():
        path = SHADER_DIR / shader_id
    if not path.exists():
        raise FileNotFoundError(f"Shader not found: {shader_id}")
    return path.read_text(encoding="utf-8").splitlines()


def expand_imports(shader_id: str, stack: tuple[str, ...] = ()) -> list[str]:
    if shader_id in stack:
        raise RuntimeError("Cyclic shader import: " + " -> ".join((*stack, shader_id)))
    out: list[str] = []
    for line in read_lines(shader_id):
        if line.startswith("#version"):
            continue
        match = IMPORT_RE.match(line)
        if match:
            imported = f"{match.group('ns')}:{match.group('path')}"
            out.extend(expand_imports(imported, (*stack, shader_id)))
        else:
            out.append(line)
    return out


def find_glslang() -> Path:
    override = os.environ.get("GLSLANG")
    if override:
        path = Path(override)
        if path.is_file():
            return path
    local = ROOT / ".analysis" / "tools" / "glslang" / "bin" / "glslang.exe"
    if local.is_file():
        return local
    found = shutil.which("glslang") or shutil.which("glslangValidator")
    if found:
        return Path(found)
    raise FileNotFoundError(
        "glslang not found. Set GLSLANG to the compiler executable or place it in "
        ".analysis/tools/glslang/bin."
    )


def vulkanize(source: str, epilogue: str | None) -> str:
    lines = source.splitlines()
    push_members: list[str] = []
    converted: list[str] = []
    needs_debug_printf = "printf(" in source
    needs_depth_range = "gl_DepthRange" in source

    for line in lines:
        # Vulkan GLSL exposes draw parameters as core built-ins; the OpenGL
        # extension line is not accepted by glslang's Vulkan front end.
        if "shader_draw_parameters" in line and line.lstrip().startswith("#extension"):
            continue
        # The OpenGL terrain shaders reuse bindings for samplers and SSBOs,
        # which is legal in GL but invalid in a single Vulkan descriptor set.
        # Move atlas/light/depth samplers to dedicated bindings.
        line = re.sub(r"(#define\s+BLOCK_MODEL_TEXTURE_BINDING\s+)\d+", r"\g<1>6", line)
        line = re.sub(r"(#define\s+LIGHTING_SAMPLER_BINDING\s+)\d+", r"\g<1>7", line)
        line = re.sub(
            r"layout\s*\(\s*binding\s*=\s*0\s*\)\s*uniform\s+sampler2D\s+blockModelAtlas\s*;",
            "layout(binding = 6) uniform sampler2D blockModelAtlas;",
            line,
        )
        line = re.sub(
            r"layout\s*\(\s*binding\s*=\s*2\s*\)\s*uniform\s+sampler2D\s+depthTex\s*;",
            "layout(binding = 8) uniform sampler2D depthTex;",
            line,
        )
        uniform = LOCATION_UNIFORM_RE.match(line)
        if uniform:
            decl = uniform.group("decl").strip()
            # Trailing comments are legal in GLSL; keep them out of the member list.
            decl = re.sub(r"//.*$", "", decl).strip()
            push_members.append(decl)
            continue
        line = line.replace("printf(", "debugPrintfEXT(")
        line = line.replace("gl_DepthRange.diff", "voxyDepthRange.x")
        line = line.replace("gl_DepthRange.near", "voxyDepthRange.y")
        line = line.replace("gl_DepthRange.far", "voxyDepthRange.z")
        converted.append(line)

    result = ["#version 460 core"]
    if needs_debug_printf:
        result.append("#extension GL_EXT_debug_printf : enable")
    if needs_depth_range:
        push_members.append("vec4 voxyDepthRange")
    if push_members:
        result.append("layout(push_constant) uniform VoxyPushConstants {")
        result.extend(f"    {member};" for member in push_members)
        result.append("};")
    result.extend(converted[1:] if converted and converted[0].startswith("#version") else converted)
    if epilogue:
        result.extend(["", epilogue])
    return "\n".join(result) + "\n"


def compile_variant(variant: dict, global_defines: dict, glslang: Path) -> tuple[bool, str]:
    source_id = variant["source"]
    stage = variant["stage"]
    name = variant["name"]
    defines = {**global_defines, **variant.get("defines", {})}

    expanded = expand_imports(source_id)
    for extra in variant.get("extraImports", []):
        expanded = expand_imports(extra) + expanded
    source = vulkanize("\n".join(expanded), variant.get("epilogue"))
    source_defined = set(re.findall(r"^\s*#define\s+([A-Za-z_]\w*)", "\n".join(expanded), re.MULTILINE))
    defines = {key: value for key, value in defines.items() if key not in source_defined}

    stem = Path(source_id).stem
    rel = Path(source_id).parent / f"{stem}-{name}.{stage}.glsl"
    tmp_path = TMP_DIR / rel
    tmp_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path.write_text(source, encoding="utf-8")

    glsl_path = GLSL_OUT_DIR / rel
    glsl_path.parent.mkdir(parents=True, exist_ok=True)
    glsl_path.write_text(source, encoding="utf-8")

    out_rel = (Path(source_id).parent / f"{stem}-{name}.{stage}.spv").as_posix()
    out_path = OUT_DIR / out_rel
    out_path.parent.mkdir(parents=True, exist_ok=True)

    cmd = [
        str(glslang),
        "-V",
        "--target-env",
        "vulkan1.2",
        "--auto-map-locations",
        "--auto-map-bindings",
        "-R",
        "-g0",
        "-S",
        stage,
    ]
    for key, value in defines.items():
        cmd.append(f"-D{key}={value}")
    cmd += ["-o", str(out_path), str(tmp_path)]

    proc = subprocess.run(cmd, capture_output=True, text=True)
    if proc.returncode != 0:
        return False, (proc.stdout + proc.stderr).strip()
    if not out_path.is_file() or out_path.stat().st_size == 0:
        return False, "glslang produced no SPIR-V output"
    with out_path.open("rb") as handle:
        if handle.read(4) != b"\x03\x02\x23\x07":
            return False, "output does not have a valid SPIR-V magic header"
    return True, f"{out_rel} ({out_path.stat().st_size} bytes)"


def main() -> int:
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    TMP_DIR.mkdir(parents=True, exist_ok=True)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    GLSL_OUT_DIR.mkdir(parents=True, exist_ok=True)
    glslang = find_glslang()

    failures: list[str] = []
    for variant in manifest["variants"]:
        ok, message = compile_variant(variant, manifest.get("globalDefines", {}), glslang)
        label = f"{variant['source']} [{variant['name']}]"
        if ok:
            print(f"OK   {label}: {message}")
        else:
            print(f"FAIL {label}:\n{message}")
            failures.append(label)

    total = len(manifest["variants"])
    print(f"\nCompiled {total - len(failures)}/{total} variants.")
    if failures:
        print("Failed variants:")
        for label in failures:
            print("  - " + label)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
