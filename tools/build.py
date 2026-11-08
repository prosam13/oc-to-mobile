#!/usr/bin/env python3
"""OC to Mobile - сборка APK без Gradle.

Цепочка: aapt2 compile -> aapt2 link -> javac -> d8 -> zip -> zipalign -> apksigner.

Примеры:
    python tools/build.py                # debug-сборка build/octomobile-<version>-debug.apk
    python tools/build.py --install      # собрать и поставить на подключённое устройство
    python tools/build.py --release      # release-сборка build/octomobile-<version>-release.apk
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP_DIR = os.path.join(ROOT, "app")
BUILD_DIR = os.path.join(ROOT, "build")
SIGN_DIR = os.path.join(ROOT, "_signing")

RES_DIR = os.path.join(APP_DIR, "res")
JAVA_DIR = os.path.join(APP_DIR, "java")
ASSETS_DIR = os.path.join(APP_DIR, "assets")
MANIFEST = os.path.join(APP_DIR, "AndroidManifest.xml")

RES_ZIP = os.path.join(BUILD_DIR, "res", "resources.zip")
LINKED_APK = os.path.join(BUILD_DIR, "res", "base.apk")
GEN_DIR = os.path.join(BUILD_DIR, "gen")
CLASSES_DIR = os.path.join(BUILD_DIR, "classes")
CLASSES_JAR = os.path.join(BUILD_DIR, "classes.jar")
DEX_DIR = os.path.join(BUILD_DIR, "dex")
UNSIGNED_APK = os.path.join(BUILD_DIR, "unsigned.apk")
ALIGNED_APK = os.path.join(BUILD_DIR, "aligned.apk")

KEYSTORE = os.path.join(SIGN_DIR, "octomobile.jks")
KS_ALIAS = "octomobile"
KS_PASS = "octomobile"        # dev-ключ; для релизов заменить и хранить вне репозитория
KS_DNAME = "CN=Octo Mobile, OU=Mobile, O=OctoMobile, C=RU"

APP_ID = "com.spz.octomobile"
# targetSdk 28 ОБЯЗАТЕЛЕН для работы рантайма: начиная с targetSdk 29 Android
# переводит процесс в домен untrusted_app, где SELinux запрещает execute_no_trans
# для app_data_file. Т.е. proot/oc-shell/opencode из files/ запустить нельзя
# (java.io.IOException: error=13, Permission denied; в audit: avc denied execute_no_trans).
# Из-за этого Play Protect ругается на установку — ставить через adb или
# «Всё равно установить». Менять TARGET_SDK можно только вместе с выносом
# исполняемых файлов из app-data (например, в lib/ как native-библиотеки).
TARGET_SDK = 28
DEFAULT_VERSION_CODE = 85
DEFAULT_VERSION_NAME = "0.3.53"


class Fail(Exception):
    pass


def log(msg: str) -> None:
    print(f"[build] {msg}", flush=True)


def run(cmd: list[str], quiet: bool = False) -> str:
    if not quiet:
        log("$ " + " ".join(_q(c) for c in cmd))
    proc = subprocess.run(cmd, capture_output=True, text=True, errors="replace")
    out = (proc.stdout or "") + (proc.stderr or "")
    if proc.returncode != 0:
        raise Fail(f"команда завершилась с кодом {proc.returncode}:\n{' '.join(cmd)}\n{out}")
    if not quiet and out.strip():
        print(out.rstrip())
    return out


def _q(arg: str) -> str:
    return f'"{arg}"' if " " in arg else arg


def clean(*paths: str) -> None:
    for p in paths:
        if os.path.isdir(p):
            shutil.rmtree(p, ignore_errors=True)
        elif os.path.isfile(p):
            os.remove(p)


# ---------------------------------------------------------------- окружение

def find_sdk() -> str:
    candidates = []
    for var in ("ANDROID_SDK_ROOT", "ANDROID_HOME"):
        v = os.environ.get(var)
        if v:
            candidates.append(v)
    candidates.append(r"E:\android-sdk")
    candidates.append(os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk"))
    for c in candidates:
        # мало platform-tools: сборке нужны ещё build-tools и platforms
        if not c:
            continue
        if not os.path.isdir(os.path.join(c, "platform-tools")):
            continue
        if not os.path.isdir(os.path.join(c, "build-tools")):
            continue
        if not os.path.isdir(os.path.join(c, "platforms")):
            continue
        return c
    raise Fail(
        "Android SDK с build-tools и platforms не найден. Задайте ANDROID_SDK_ROOT."
    )


def find_build_tools(sdk: str) -> str:
    base = os.path.join(sdk, "build-tools")
    if not os.path.isdir(base):
        raise Fail(f"нет каталога build-tools в {sdk}")
    versions = [d for d in os.listdir(base) if os.path.isdir(os.path.join(base, d))]
    if not versions:
        raise Fail("build-tools не установлены")
    versions.sort(key=lambda v: [int(x) for x in re.findall(r"\d+", v)])
    return os.path.join(base, versions[-1])


def find_android_jar(sdk: str) -> str:
    base = os.path.join(sdk, "platforms")
    if not os.path.isdir(base):
        raise Fail(f"нет каталога platforms в {sdk}")
    # компилируем против стабильного API, targetSdk всё равно 28
    for pref in ("android-34", "android-35", "android-36"):
        p = os.path.join(base, pref, "android.jar")
        if os.path.isfile(p):
            return p
    versions = sorted(
        (d for d in os.listdir(base) if os.path.isfile(os.path.join(base, d, "android.jar"))),
        key=lambda v: [int(x) for x in re.findall(r"\d+", v)],
    )
    if not versions:
        raise Fail("android.jar не найден")
    return os.path.join(base, versions[-1], "android.jar")


def tool(build_tools: str, name: str) -> str:
    for ext in (".bat", ".exe", ""):
        p = os.path.join(build_tools, name + ext)
        if os.path.isfile(p):
            return p
    found = shutil.which(name)
    if found:
        return found
    raise Fail(f"не найден инструмент {name} в {build_tools}")


def java_tool(name: str) -> str:
    home = os.environ.get("JAVA_HOME")
    if home:
        for ext in (".exe", ".bat", ""):
            p = os.path.join(home, "bin", name + ext)
            if os.path.isfile(p):
                return p
    found = shutil.which(name)
    if found:
        return found
    raise Fail(f"не найден {name}. Установите JDK 17 и задайте JAVA_HOME.")


# ---------------------------------------------------------------- шаги

def ensure_keystore() -> None:
    os.makedirs(SIGN_DIR, exist_ok=True)
    if os.path.isfile(KEYSTORE):
        return
    log("создаю keystore (один раз, хранить вне репозитория)")
    run([
        java_tool("keytool"), "-genkeypair",
        "-keystore", KEYSTORE,
        "-alias", KS_ALIAS,
        "-keyalg", "RSA", "-keysize", "2048",
        "-validity", "10000",
        "-storepass", KS_PASS, "-keypass", KS_PASS,
        "-dname", KS_DNAME,
    ])


def compile_resources(aapt2: str, android_jar: str) -> None:
    os.makedirs(os.path.dirname(RES_ZIP), exist_ok=True)
    if os.path.isdir(RES_DIR) and os.listdir(RES_DIR):
        run([aapt2, "compile", "--dir", RES_DIR, "-o", RES_ZIP])
    else:
        raise Fail("нет ресурсов в app/res")


def staged_assets(with_runtime: bool) -> str | None:
    """Каталог ассетов для aapt2.

    payload рантайма весит ~344 МБ, и тащить его в каждый отладочный APK
    бессмысленно: на x86_64-эмуляторе aarch64-бинарник всё равно не запустится.
    Поэтому по умолчанию рантайм исключается, а `--with-runtime` подключает
    полный каталог as-is (без копирования 344 МБ).
    """
    if not os.path.isdir(ASSETS_DIR):
        return None
    if with_runtime:
        return ASSETS_DIR
    out = os.path.join(BUILD_DIR, "assets")
    if os.path.isdir(out):
        shutil.rmtree(out)
    os.makedirs(out, exist_ok=True)
    for name in os.listdir(ASSETS_DIR):
        if name == "runtime":
            continue
        src = os.path.join(ASSETS_DIR, name)
        dst = os.path.join(out, name)
        if os.path.isdir(src):
            shutil.copytree(src, dst)
        else:
            shutil.copy2(src, dst)
    return out


def staged_manifest(release: bool) -> str:
    """Отладочная сборка остаётся debuggable (WebView CDP), релизная — нет."""
    if not release:
        return MANIFEST
    with open(MANIFEST, encoding="utf-8") as f:
        text = f.read()
    # Снимаем android:debuggable="true" из <application> независимо от
    # отступа, порядка атрибутов и вида перевода строки.
    stripped, n = re.subn(
        r'\s+android:debuggable="true"(?=\s|/?>)',
        "", text)
    if n == 0:
        log("ВНИМАНИЕ: android:debuggable не найден в манифесте")
    if 'android:debuggable="true"' in stripped:
        raise RuntimeError(
            "Ошибка staged-манифеста: android:debuggable=\"true\" остался "
            "после снятия — release-сборка стала бы debuggable")
    out = os.path.join(BUILD_DIR, "AndroidManifest.xml")
    with open(out, "w", encoding="utf-8") as f:
        f.write(stripped)
    return out


def link_resources(aapt2: str, android_jar: str, version_code: int, version_name: str,
                   with_runtime: bool, release: bool = False) -> None:
    cmd = [
        aapt2, "link",
        "-o", LINKED_APK,
        "-I", android_jar,
        "--manifest", staged_manifest(release),
        "-R", RES_ZIP,
        "--java", GEN_DIR,
        "--min-sdk-version", "28",
        "--target-sdk-version", str(TARGET_SDK),
        "--version-code", str(version_code),
        "--version-name", version_name,
        "--auto-add-overlay",
    ]
    assets = staged_assets(with_runtime)
    if assets:
        cmd += ["-A", assets]
    if not with_runtime:
        log("ассеты без рантайма (для сборки с бинарником: --with-runtime)")
    run(cmd)


def java_sources() -> list[str]:
    files = []
    for root, _dirs, names in os.walk(JAVA_DIR):
        files += [os.path.join(root, n) for n in names if n.endswith(".java")]
    for root, _dirs, names in os.walk(GEN_DIR):
        files += [os.path.join(root, n) for n in names if n.endswith(".java")]
    files.sort()
    if not files:
        raise Fail("нет java-исходников")
    return files


def compile_java(javac: str, android_jar: str) -> None:
    clean(CLASSES_DIR)
    os.makedirs(CLASSES_DIR, exist_ok=True)
    args_file = os.path.join(BUILD_DIR, "javac.args")
    with open(args_file, "w", encoding="utf-8") as f:
        f.write("\n".join(_javac_path(p) for p in java_sources()))
    run([
        javac,
        "-nowarn",
        "--release", "8",
        "-classpath", android_jar,
        "-encoding", "UTF-8",
        "-d", CLASSES_DIR,
        "@" + args_file,
    ])


def _javac_path(p: str) -> str:
    return p.replace("\\", "/")


def make_jar() -> None:
    clean(CLASSES_JAR)
    with zipfile.ZipFile(CLASSES_JAR, "w", zipfile.ZIP_DEFLATED) as z:
        for root, _dirs, names in os.walk(CLASSES_DIR):
            for n in names:
                if n.endswith(".class"):
                    full = os.path.join(root, n)
                    z.write(full, os.path.relpath(full, CLASSES_DIR).replace("\\", "/"))


def dex(d8: str, android_jar: str) -> None:
    clean(DEX_DIR)
    os.makedirs(DEX_DIR, exist_ok=True)
    run([d8, "--release", "--min-api", "28", "--lib", android_jar, "--output", DEX_DIR, CLASSES_JAR])


def package_apk() -> None:
    clean(UNSIGNED_APK)
    dex_file = os.path.join(DEX_DIR, "classes.dex")
    if not os.path.isfile(dex_file):
        raise Fail("d8 не выдал classes.dex")
    with zipfile.ZipFile(LINKED_APK) as src, zipfile.ZipFile(UNSIGNED_APK, "w", zipfile.ZIP_DEFLATED) as dst:
        for item in src.infolist():
            dst.writestr(item, src.read(item.filename))
        dst.write(dex_file, "classes.dex")


def align(zipalign: str) -> None:
    clean(ALIGNED_APK)
    run([zipalign, "-f", "-p", "4", UNSIGNED_APK, ALIGNED_APK])


def sign(apksigner: str, out_apk: str) -> None:
    clean(out_apk)
    run([
        apksigner, "sign",
        "--ks", KEYSTORE,
        "--ks-key-alias", KS_ALIAS,
        "--ks-pass", f"pass:{KS_PASS}",
        "--key-pass", f"pass:{KS_PASS}",
        "--v1-signing-enabled", "true",
        "--v2-signing-enabled", "true",
        "--v3-signing-enabled", "true",
        "--out", out_apk,
        ALIGNED_APK,
    ], quiet=True)


def verify(apksigner: str, apk: str) -> None:
    out = run([apksigner, "verify", "--print-certs", "--min-sdk-version", "28", apk], quiet=True)
    for line in out.splitlines():
        if "SHA-256" in line or "Signer" in line:
            log("  " + line.strip())


# ---------------------------------------------------------------- main

def main(argv: list[str]) -> int:
    ap = argparse.ArgumentParser(description="Сборка OC to Mobile без Gradle")
    ap.add_argument("--install", action="store_true", help="поставить на устройство через adb")
    ap.add_argument("--release", action="store_true", help="release-имя артефакта")
    ap.add_argument("--version-code", type=int, default=DEFAULT_VERSION_CODE)
    ap.add_argument("--version-name", default=DEFAULT_VERSION_NAME)
    ap.add_argument("--with-runtime", action="store_true",
                    help="вложить payload рантайма (~344 МБ) в APK")
    args = ap.parse_args(argv)

    t0 = time.time()
    sdk = find_sdk()
    bt = find_build_tools(sdk)
    android_jar = find_android_jar(sdk)
    log(f"SDK: {sdk}")
    log(f"build-tools: {os.path.basename(bt)}")
    log(f"android.jar: {android_jar}")

    aapt2 = tool(bt, "aapt2")
    d8 = tool(bt, "d8")
    zipalign = tool(bt, "zipalign")
    apksigner = tool(bt, "apksigner")
    javac = java_tool("javac")

    os.makedirs(BUILD_DIR, exist_ok=True)
    ensure_keystore()

    log("1/8 ресурсы")
    compile_resources(aapt2, android_jar)
    log("2/8 link")
    link_resources(aapt2, android_jar, args.version_code, args.version_name,
                   args.with_runtime, args.release)
    log("3/8 javac")
    compile_java(javac, android_jar)
    log("4/8 jar классов")
    make_jar()
    log("5/8 d8")
    dex(d8, android_jar)
    log("6/8 упаковка")
    package_apk()
    log("7/8 zipalign")
    align(zipalign)
    suffix = "release" if args.release else "debug"
    out_apk = os.path.join(BUILD_DIR, f"octomobile-{args.version_name}-{suffix}.apk")
    log("8/8 подпись")
    sign(apksigner, out_apk)
    verify(apksigner, out_apk)

    size = os.path.getsize(out_apk) / (1024 * 1024)
    log(f"готово: {out_apk} ({size:.1f} МБ) за {time.time() - t0:.1f} с")

    if args.install:
        adb = os.path.join(sdk, "platform-tools", "adb.exe")
        if not os.path.isfile(adb):
            adb = shutil.which("adb") or "adb"
        run([adb, "install", "-r", "-t", out_apk])
        run([adb, "shell", "am", "start", "-n", f"{APP_ID}/.MainActivity"])
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main(sys.argv[1:]))
    except Fail as e:
        print(f"[build] ОШИБКА: {e}", file=sys.stderr)
        sys.exit(1)
