#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Собирает офлайн-payload рантайма для OC to Mobile (ARM64) в app/assets/runtime/<abi>/.

PoC opencode 2.6.7: официальные Termux-пакеты (opencode, bun, ripgrep, libc++, libicu,
pcre2) + proot/libtalloc/libandroid-shmem из termux-main и Termux bootstrap.

Запускается на ПК. Только stdlib. Python 3.10+.
"""

import argparse
import gzip
import hashlib
import io
import json
import lzma
import shutil
import sys
import tarfile
import tempfile
import urllib.request
import zipfile
from datetime import datetime, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOWNLOADS = ROOT.resolve().parent / "downloads"
DEB_DIR = DOWNLOADS / "termux267"
OUT = ROOT / "app" / "assets" / "runtime"

BOOTSTRAP_URL = "https://github.com/termux/termux-packages/releases/latest/download/bootstrap-aarch64.zip"
APT_ROOTS = [
    "https://packages.termux.dev/apt/termux-main",
    "https://packages-cf.termux.dev/apt/termux-main",
    "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main",
]

USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) fetch_runtime.py/2.0"

# Абсолютный префикс внутри Termux-сборки JS и реальный путь приложения.
# Context.getFilesDir() на Android — /data/user/0/<pkg>/files (getAbsolutePath не
# канонизирует симлинк /data/data), поэтому GuestShell привязывает именно этот $F.
TERMUX_PREFIX = "/data/data/com.termux/files/usr"
APP_PREFIX = "/data/user/0/com.spz.octomobile/files/usr"

# Единственная библиотека libopentui под Android aarch64/bionic в пакете opencode 2.6.7.
OPENTUI_KEEP = "libopentui-9zg1h6k6.so"


def http_get(url: str, timeout: int = 120) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.read()


def http_download(url: str, dest: Path, expected_sha256: str | None = None, force: bool = False) -> Path:
    """Скачивает в кэш _work/downloads/termux267/, повторный запуск не качает заново."""
    if dest.exists() and not force:
        if expected_sha256 is None:
            print(f"  [кэш] {dest.name} ({dest.stat().st_size} байт)")
            return dest
        if sha256_file(dest) == expected_sha256:
            print(f"  [кэш] {dest.name} ({dest.stat().st_size} байт, sha256 совпал)")
            return dest
        print(f"  [кэш битый] {dest.name} — перекачиваю")
        dest.unlink()
    dest.parent.mkdir(parents=True, exist_ok=True)
    print(f"  [скачаю] {url}")
    data = http_get(url, timeout=600)
    tmp = dest.with_suffix(dest.suffix + ".part")
    tmp.write_bytes(data)
    tmp.replace(dest)
    if expected_sha256 is not None:
        got = sha256_file(dest)
        if got != expected_sha256:
            raise SystemExit(f"ОШИБКА: sha256 {dest.name}: ожидалось {expected_sha256}, получено {got}")
    print(f"  [ок] {dest.name}: {len(data)} байт")
    return dest


def sha256_file(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def fetch_bootstrap(force: bool) -> tuple[Path, str, str]:
    """Возвращает (путь, url, версия). Версию берём из GitHub API по тегу релиза."""
    url = BOOTSTRAP_URL
    version = "latest"
    try:
        meta = json.loads(http_get("https://api.github.com/repos/termux/termux-packages/releases/latest"))
        version = str(meta.get("tag_name") or meta.get("name") or "latest")
        assets = [a["name"] for a in meta.get("assets", [])]
        exact = [a for a in assets if a == "bootstrap-aarch64.zip"]
        prefixed = [a for a in assets if a.startswith("bootstrap") and "aarch64" in a and a.endswith(".zip")]
        if exact:
            name = exact[0]
        elif prefixed:
            name = prefixed[0]
        else:
            raise SystemExit("ОШИБКА: в последнем релизе termux-packages нет bootstrap-aarch64.zip; ассеты: " + ", ".join(assets))
        url = f"https://github.com/termux/termux-packages/releases/latest/download/{name}"
    except SystemExit:
        raise
    except Exception as e:
        try:
            req = urllib.request.Request(BOOTSTRAP_URL, headers={"User-Agent": USER_AGENT})
            urllib.request.urlopen(req, timeout=30).close()
        except Exception as e2:
            raise SystemExit(f"ОШИБКА: bootstrap недоступен. GitHub API: {e}; прямой URL {BOOTSTRAP_URL}: {e2}")
    p = http_download(url, DOWNLOADS / "bootstrap-aarch64.zip", force=force)
    return p, url, version


def fetch_packages_index(force: bool) -> tuple[str, str]:
    """Ищем доступное зеркало и возвращаем (зеркало, распакованный текст Packages)."""
    last_err = None
    for root in APT_ROOTS:
        for name in ("Packages.xz", "Packages.gz", "Packages"):
            url = f"{root}/dists/stable/main/binary-aarch64/{name}"
            try:
                raw = http_get(url)
            except Exception as e:
                last_err = f"{url} -> {e}"
                continue
            if name.endswith(".xz"):
                text = lzma.decompress(raw).decode("utf-8")
            elif name.endswith(".gz"):
                text = gzip.decompress(raw).decode("utf-8")
            else:
                text = raw.decode("utf-8")
            print(f"  [ок] индекс {url}")
            return root, text
    raise SystemExit(f"ОШИБКА: ни один apt-зеркало недоступно. Последняя ошибка: {last_err}")


def parse_packages(text: str) -> dict[str, dict[str, str]]:
    pkgs: dict[str, dict[str, str]] = {}
    block: dict[str, str] = {}
    for line in text.splitlines():
        if not line.strip():
            if block.get("Package"):
                pkgs.setdefault(block["Package"], block)
            block = {}
            continue
        if line[0].isspace():
            continue
        key, sep, val = line.partition(":")
        if sep:
            block[key.strip()] = val.strip()
    if block.get("Package"):
        pkgs.setdefault(block["Package"], block)
    return pkgs


def fetch_deb(pkgs: dict[str, dict[str, str]], root: str, pkg: str, force: bool) -> tuple[Path, str, str | None]:
    info = pkgs.get(pkg)
    if not info:
        raise SystemExit(f"ОШИБКА: пакет {pkg} не найден в индексе termux-main (binary-aarch64)")
    filename = info.get("Filename")
    if not filename:
        raise SystemExit(f"ОШИБКА: у пакета {pkg} нет поля Filename в индексе")
    url = f"{root}/{filename}"
    version = info.get("Version", "?")
    p = http_download(url, DEB_DIR / Path(filename).name, force=force)
    return p, url, version


def extract_deb_member(deb: Path, member_prefixes: tuple[str, ...]) -> dict[str, bytes]:
    """Распаковка .deb (ar) чистым stdlib. Возвращает {имя_в_архиве: содержимое}."""
    raw = deb.read_bytes()
    if raw[:8] != b"!<arch>\n":
        raise SystemExit(f"ОШИБКА: {deb.name} — это не ar-архив (.deb)")
    pos = 8
    members: dict[str, bytes] = {}
    while pos < len(raw):
        hdr = raw[pos:pos + 60]
        if len(hdr) < 60:
            break
        name = hdr[0:16].decode("ascii").rstrip()
        try:
            size = int(hdr[48:58].decode("ascii").strip())
        except ValueError:
            raise SystemExit(f"ОШИБКА: {deb.name}: некорректный ar-заголовок")
        body = raw[pos + 60: pos + 60 + size]
        pos += 60 + size + (size % 2)
        members[name] = body
    data_name = None
    for cand in ("data.tar.xz", "data.tar.gz", "data.tar.zst", "data.tar"):
        if cand in members:
            data_name = cand
            break
    if data_name is None:
        for n in members:
            if n.rstrip("/") in ("data.tar.xz", "data.tar.gz", "data.tar.zst", "data.tar"):
                data_name = n
                break
    if data_name is None:
        names = ", ".join(members)
        raise SystemExit(f"ОШИБКА: в {deb.name} нет data.tar.xz/.gz/.zst. Члены архива: {names}")
    data = members[data_name]
    if data_name.rstrip("/").endswith(".zst") or data[:4] == b"\x28\xb5\x2f\xfd":
        raise SystemExit("ОШИБКА: data.tar.zst (zstd) — stdlib не умеет zstd. Нужен deb со сжатием xz/gz.")
    tiob = io.BytesIO(data)
    out: dict[str, bytes] = {}
    with tarfile.open(fileobj=tiob, mode="r:*") as tf:
        entries = {m.name: m for m in tf.getmembers()}

        def resolve(name: str) -> bytes:
            """Разворачивает цепочку симлинков/жёстких ссылок и читает содержимое."""
            m = entries[name]
            for _ in range(10):
                if not (m.issym() or m.islnk()):
                    f = tf.extractfile(m)
                    return f.read() if f else b""
                target = m.linkname
                cand = "./" + str(Path(name).parent / Path(target).name).replace("\\", "/")
                nxt = None
                if cand in entries:
                    nxt = cand
                else:
                    base = target.lstrip("./")
                    for k in entries:
                        if k.lstrip("./") == base or k.lstrip("./").endswith("/" + base):
                            nxt = k
                            break
                if nxt is None:
                    raise SystemExit(f"ОШИБКА: симлинк {name} -> {target}: цель не найдена в архиве")
                name, m = nxt, entries[nxt]
            raise SystemExit(f"ОШИБКА: слишком длинная цепочка симлинков у {name}")

        for m in tf.getmembers():
            norm = m.name.lstrip("./")
            if any(norm == p or norm.startswith(p + "/") for p in member_prefixes):
                content = resolve(m.name)
                key = m.name.lstrip("./")
                if key not in out:
                    out[key] = content
    return out


def pick_from_tar(tar_files: dict[str, bytes], wanted: str) -> bytes:
    """Ищем путь .../<wanted> среди распакованных файлов deb."""
    exact = f"data/data/com.termux/files/usr/{wanted}"
    if exact in tar_files:
        return tar_files[exact]
    for k, v in tar_files.items():
        if k.endswith("/" + wanted) or k == wanted:
            return v
    raise SystemExit(f"ОШИБКА: путь {wanted} не найден в tar-архиве deb (есть: {list(tar_files)[:10]}...)")


def check_elf(name: str, data: bytes) -> None:
    if len(data) < 20 or data[:4] != b"\x7fELF":
        raise SystemExit(f"ОШИБКА: {name} — не ELF (магия не совпала)")
    ei_class = data[4]
    e_machine = int.from_bytes(data[18:20], "little")
    if ei_class != 2:
        raise SystemExit(f"ОШИБКА: {name} — не 64-битный ELF (EI_CLASS={ei_class})")
    if e_machine != 0xB7:
        raise SystemExit(f"ОШИБКА: {name} — не AArch64 (e_machine=0x{e_machine:X}, ожидалось 0xB7)")


def add_zip_entry(zf: zipfile.ZipFile, rel: str, data: bytes, mode: int = 0o644) -> None:
    zi = zipfile.ZipInfo(rel, date_time=(2026, 1, 1, 0, 0, 0))
    zi.compress_type = zipfile.ZIP_DEFLATED
    zi.create_system = 3  # Unix
    zi.external_attr = (0o100000 | (mode & 0o7777)) << 16
    zf.writestr(zi, data)


def build_opencode_js_zip(opencode_lib: dict[str, bytes], dest_zip: Path) -> tuple[int, int]:
    """Собирает lib/opencode/* (JS + нужные ассеты) с переписанным префиксом пути."""
    prefix = TERMUX_PREFIX.encode("ascii")
    app_prefix = APP_PREFIX.encode("ascii")
    lib_prefix = "data/data/com.termux/files/usr/lib/opencode/"
    rewritten = 0
    entries = 0
    with zipfile.ZipFile(dest_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        for key in sorted(opencode_lib):
            if not key.startswith(lib_prefix):
                continue
            rel_inside = key[len(lib_prefix):]
            if not rel_inside or "/" in rel_inside:
                continue
            base = rel_inside
            if base.startswith("opencode-pty-"):
                continue  # отдельный бинарник server/opencode-pty
            if base.startswith("libopentui-") and base != OPENTUI_KEEP:
                continue  # x86_64/glibc-варианты и прочие платформы
            if base.startswith("opentui-"):
                continue  # windows dll
            data = opencode_lib[key]
            if base.endswith(".js"):
                cnt = data.count(prefix)
                if cnt:
                    data = data.replace(prefix, app_prefix)
                    rewritten += cnt
            add_zip_entry(zf, f"lib/opencode/{base}", data, 0o644)
            entries += 1
    return entries, rewritten


def main() -> None:
    ap = argparse.ArgumentParser(description="Сборка офлайн-payload рантайма OC to Mobile (opencode 2.6.7 PoC)")
    ap.add_argument("--abi", default="arm64-v8a")
    ap.add_argument("--force", action="store_true", help="перекачать из кэша")
    args = ap.parse_args()

    abi = args.abi
    out_dir = OUT / abi
    print(f"== Сборка payload: {abi} ==")

    # --- bootstrap ---
    print("[1/5] Termux bootstrap")
    bootstrap_path, bootstrap_url, bootstrap_version = fetch_bootstrap(args.force)

    # --- apt индекс + пакеты ---
    print("[2/5] Termux-пакеты (proot, libtalloc, libandroid-shmem, opencode, bun, ripgrep, libc++, libicu, pcre2)")
    root, index_text = fetch_packages_index(args.force)
    pkgs = parse_packages(index_text)
    deb_pkgs = [
        "proot", "libtalloc", "libandroid-shmem",
        "opencode", "bun", "ripgrep", "libc++", "libicu", "pcre2",
    ]
    deb_paths: dict[str, tuple[Path, str, str | None]] = {}
    for pkg in deb_pkgs:
        deb_paths[pkg] = fetch_deb(pkgs, root, pkg, args.force)
        print(f"  {pkg}: {deb_paths[pkg][2]}")

    # --- выходной каталог ---
    if out_dir.exists():
        shutil.rmtree(out_dir)
    (out_dir / "bin").mkdir(parents=True)
    (out_dir / "lib").mkdir()
    (out_dir / "server").mkdir()

    files: list[dict] = []

    def add_file(rel: str, data: bytes | None, src: Path | None = None, mode: int | None = None) -> None:
        dest = out_dir / rel
        dest.parent.mkdir(parents=True, exist_ok=True)
        if src is not None:
            shutil.copyfile(src, dest)
        else:
            dest.write_bytes(data)
        if mode is not None:
            dest.chmod(mode)
        elif not sys.platform.startswith("win"):
            dest.chmod(0o755)
        size = dest.stat().st_size
        print(f"  + {rel}: {size} байт")
        files.append({"path": rel, "size": size, "sha256": sha256_file(dest)})

    print("[3/5] Сборка структуры")
    add_file("bootstrap.zip", None, src=bootstrap_path, mode=None)

    # proot
    proot_tar = extract_deb_member(deb_paths["proot"][0], (
        "data/data/com.termux/files/usr/bin",
        "data/data/com.termux/files/usr/lib",
        "data/data/com.termux/files/usr/libexec",
    ))
    add_file("bin/proot", pick_from_tar(proot_tar, "bin/proot"), mode=0o700)
    add_file("libexec/proot/loader", pick_from_tar(proot_tar, "libexec/proot/loader"), mode=0o700)
    add_file("libexec/proot/loader32", pick_from_tar(proot_tar, "libexec/proot/loader32"), mode=0o700)

    # libtalloc (может быть симлинком — extract_deb_member разворачивает)
    talloc_tar = extract_deb_member(deb_paths["libtalloc"][0], (
        "data/data/com.termux/files/usr/lib/libtalloc.so.2",
    ))
    add_file("lib/libtalloc.so.2", pick_from_tar(talloc_tar, "lib/libtalloc.so.2"))

    # libandroid-shmem
    shmem_tar = extract_deb_member(deb_paths["libandroid-shmem"][0], (
        "data/data/com.termux/files/usr/lib/libandroid-shmem.so",
    ))
    add_file("lib/libandroid-shmem.so", pick_from_tar(shmem_tar, "lib/libandroid-shmem.so"))

    # libc++
    libcxx_tar = extract_deb_member(deb_paths["libc++"][0], (
        "data/data/com.termux/files/usr/lib/libc++_shared.so",
    ))
    add_file("lib/libc++_shared.so", pick_from_tar(libcxx_tar, "lib/libc++_shared.so"))

    # libicu: распаковываем версионированные .so.79.1 под именами SONAME .so.79
    icu_tar = extract_deb_member(deb_paths["libicu"][0], (
        "data/data/com.termux/files/usr/lib/libicudata.so.79.1",
        "data/data/com.termux/files/usr/lib/libicui18n.so.79.1",
        "data/data/com.termux/files/usr/lib/libicuuc.so.79.1",
    ))
    add_file("lib/libicudata.so.79", pick_from_tar(icu_tar, "lib/libicudata.so.79.1"))
    add_file("lib/libicui18n.so.79", pick_from_tar(icu_tar, "lib/libicui18n.so.79.1"))
    add_file("lib/libicuuc.so.79", pick_from_tar(icu_tar, "lib/libicuuc.so.79.1"))

    # pcre2 (для rg)
    pcre_tar = extract_deb_member(deb_paths["pcre2"][0], (
        "data/data/com.termux/files/usr/lib/libpcre2-8.so",
    ))
    add_file("lib/libpcre2-8.so", pick_from_tar(pcre_tar, "lib/libpcre2-8.so"))

    # bun / ripgrep
    bun_tar = extract_deb_member(deb_paths["bun"][0], (
        "data/data/com.termux/files/usr/bin/bun",
    ))
    add_file("server/bun", pick_from_tar(bun_tar, "bin/bun"), mode=0o700)
    rg_tar = extract_deb_member(deb_paths["ripgrep"][0], (
        "data/data/com.termux/files/usr/bin/rg",
    ))
    add_file("server/rg", pick_from_tar(rg_tar, "bin/rg"), mode=0o700)

    # opencode: JS + ассеты в zip, opencode-pty отдельным файлом
    print("[4/5] opencode 2.6.7: JS/ассеты и opencode-pty")
    opencode_lib = extract_deb_member(deb_paths["opencode"][0], (
        "data/data/com.termux/files/usr/lib/opencode",
    ))
    pty_items = [(k, v) for k, v in opencode_lib.items()
                 if k.rsplit("/", 1)[-1].startswith("opencode-pty-")]
    if not pty_items:
        raise SystemExit("ОШИБКА: в пакете opencode не найден opencode-pty-*")
    pty_name, pty_data = sorted(pty_items)[0]
    print(f"  pty: {pty_name.rsplit('/', 1)[-1]} ({len(pty_data)} байт)")
    add_file("server/opencode-pty", pty_data, mode=0o700)

    with tempfile.TemporaryDirectory() as td:
        zip_path = Path(td) / "opencode-js.zip"
        entries, rewritten = build_opencode_js_zip(opencode_lib, zip_path)
        print(f"  opencode-js.zip: файлов {entries}, замен префикса {rewritten}")
        if rewritten == 0:
            raise SystemExit("ОШИБКА: не заменено ни одного Termux-префикса в JS")
        add_file("server/opencode-js.zip", None, src=zip_path, mode=0o644)

    # --- ELF проверка ---
    print("[5/5] Проверка ELF (aarch64, 64-bit)")
    elf_files = [
        "bin/proot", "libexec/proot/loader",
        "lib/libtalloc.so.2", "lib/libandroid-shmem.so",
        "lib/libc++_shared.so", "lib/libicudata.so.79", "lib/libicui18n.so.79",
        "lib/libicuuc.so.79", "lib/libpcre2-8.so",
        "server/bun", "server/rg", "server/opencode-pty",
    ]
    for rel in elf_files:
        check_elf(rel, (out_dir / rel).read_bytes())
        print(f"  [elf ok] {rel}")

    # --- манифест ---
    def ver(pkg: str) -> str:
        return deb_paths[pkg][2] or deb_paths[pkg][1]

    manifest = {
        "abi": abi,
        "created": datetime.now(timezone.utc).isoformat(),
        "sources": {
            "bootstrap": {"url": bootstrap_url, "version": bootstrap_version},
            "packages": {
                "proot": ver("proot"),
                "libtalloc": ver("libtalloc"),
                "libandroid-shmem": ver("libandroid-shmem"),
                "opencode": ver("opencode"),
                "bun": ver("bun"),
                "ripgrep": ver("ripgrep"),
                "libc++": ver("libc++"),
                "libicu": ver("libicu"),
                "pcre2": ver("pcre2"),
            },
            "server": {
                "version": "2.6.7",
                "origin": "Termux opencode_2.6.7_aarch64.deb (bun 1.5.0)",
                "pty": pty_name.rsplit("/", 1)[-1],
            },
        },
        "files": files,
    }
    manifest_path = out_dir / "payload.json"
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    total = sum(f["size"] for f in files) + manifest_path.stat().st_size
    print(f"\n== Готово ==")
    print(f"Payload: {out_dir}")
    print(f"Файлов: {len(files)}, суммарный размер: {total} байт ({total / 1024 / 1024:.1f} МиБ)")
    print(f"Манифест: {manifest_path}")


if __name__ == "__main__":
    main()
