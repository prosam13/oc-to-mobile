# tools/dev — постоянные служебные скрипты

Скрипты для сопровождения проекта, которые раньше жили во временной папке и
пропадали при чистке `%TEMP%`. Все они импортируют **только стандартную
библиотеку Python**, а внешние вызовы делают лишь через `gh` (и `adb`, если он
когда-нибудь понадобится). Запуск: `python tools/dev/<скрипт> ...`.

Все пути по умолчанию считаются от корня проекта (`_work/main`), поэтому
запускать их можно из любого каталога.

## extract_pty_daemon.py

Достаёт вшитый демон `opencode-pty` из бинаря `server/opencode`. Демон лежит в
бинаре как bunfs-запись `/$bunfs/root/opencode-pty-*`; рядом в метаданных bun
хранятся `sha256` (hex) и версия. Скрипт сканирует ELF-кандидатов (aarch64),
перебирает длину `ELF-размер .. +8192` и сверяет `sha256`.

```bash
# найти и напечатать offset, base-размер, реальную длину, sha256, версию — без записи
python tools/dev/extract_pty_daemon.py --scan-only

# извлечь в _work/stage0/opencode-pty-<version>
python tools/dev/extract_pty_daemon.py

# свой бинарь и свой путь вывода
python tools/dev/extract_pty_daemon.py --binary path/to/opencode --out out/opencode-pty-0.6.0
```

## stage_upstream.py

Распаковывает upstream `.deb` без внешних утилит (`ar` + `lzma` + `tarfile`).
Достаёт `bin/opencode` и `lib/opencode/libopencode-crhandler.so`, сохраняет
прежние файлы в `<stage0>/bak-<timestamp>/`, раскладывает новые в дерево Termux
`usr` внутри stage0 и печатает размеры и `sha256`.

```bash
python tools/dev/stage_upstream.py path/to/opencode_2.3.2_aarch64.deb
python tools/dev/stage_upstream.py path/to/opencode.deb --stage0 E:/project_opencode/opencode_android/_work/stage0
```

## gh_docs.py

Чтение и запись `README.md` / `NOTICES.md` в репозиториях через `gh api`.
`get` скачивает `content` (base64) в файл, `put` читает локальный файл,
получает текущий `sha` и делает `PUT contents`.

```bash
# скачать NOTICES.md (по умолчанию во Temp; можно указать --out)
python tools/dev/gh_docs.py get --repo prosam13/oc-to-mobile --path NOTICES.md --out _work/stage0/NOTICES.md

# загрузить README.md
python tools/dev/gh_docs.py put --repo prosam13/opencode_android --path README.md --file README.md --message "docs: update README"
```

## release_publish.py

Публикует релиз APK в оба репозитория: копирует APK в
`build/OC-to-Mobile-<version>.apk` и вызывает `gh release create v<version>` с
заголовком `OC to Mobile <version>`, `--notes-file` и `--latest`.

```bash
python tools/dev/release_publish.py \
    --version 0.3.54 \
    --apk build/octomobile-0.3.54-release.apk \
    --notes _work/stage0/release-0.3.54.md

# только один репозиторий
python tools/dev/release_publish.py --version 0.3.54 --apk build/app.apk --notes notes.md \
    --repos prosam13/opencode_android
```

Требуется авторизованный `gh` (аккаунт с доступом к репозиториям).
