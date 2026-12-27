# Сторонние компоненты и лицензии

OC to Mobile не содержит собственного сервера и не пересобирает opencode. Приложение
распространяет готовые сторонние бинарники в неизменном виде и запускает их на
устройстве. Ниже — что именно поставляется, откуда взято и под какой лицензией.

Версии и контрольные суммы зафиксированы в `app/assets/runtime/arm64-v8a/payload.json`
(генерируется `tools/fetch_runtime.py`, поле `sources`).

## Состав payload

| Компонент | Файл в payload | Версия | Лицензия | Источник |
|---|---|---|---|---|
| opencode (сервер + агент) | `server/opencode-js.zip`, `server/opencode-pty` | 2.6.7 | MIT | Termux-пакет `opencode_2.6.7_aarch64.deb` (сборка opencode под Android/bionic) |
| Русский hunspell-словарь (в составе объединённого en-US) | `app/assets/spell/en-US.dic`, `app/assets/spell/en-US.aff` | — | MPL-2.0 | LibreOffice dictionaries (`ru_RU`) |
| bun (рантайм сервера) | `server/bun` | 1.5.0 | MIT | Termux-пакет `bun` |
| ripgrep | `server/rg` | 16.0.0 | MIT OR Unlicense | Termux-пакет `ripgrep` |
| Termux bootstrap (userland) | `bootstrap.zip` | `bootstrap-2026.12.20-r1+apt.android-7` | GPL-2.0, GPL-3.0, LGPL, BSD, MIT | `termux/termux-packages` |
| proot | `bin/proot`, `libexec/proot/loader`, `libexec/proot/loader32` | 5.1.107.105 | GPL-2.0 | `termux/proot` |
| talloc | `lib/libtalloc.so.2` | 2.6.0 | LGPL-3.0-or-later | `termux/libtalloc` |
| libandroid-shmem | `lib/libandroid-shmem.so` | 0.7 | BSD-3-Clause | `termux/libandroid-shmem` |
| libc++ | `lib/libc++_shared.so` | 30 | Apache-2.0 (с исключением LLVM) | Termux-пакет `libc++` |
| libicu | `lib/libicudata.so.79`, `lib/libicui18n.so.79`, `lib/libicuuc.so.79` | 79.1 | Unicode License V3 (ICU) | Termux-пакет `libicu` |
| pcre2 | `lib/libpcre2-8.so` | 10.50 | BSD-3-Clause | Termux-пакет `pcre2` |
| Иконки интерфейса | `app/res/drawable/` | — | Apache-2.0 | Material Icons, <https://fonts.google.com/icons> |

## Тексты лицензий и исходники

| Компонент | Лицензия | Исходники / полный текст |
|---|---|---|
| opencode | MIT, Copyright SST / opencode contributors | <https://github.com/sst/opencode>; Android-сборка — Termux-пакет `opencode` в <https://github.com/termux/termux-packages> |
| Русский hunspell-словарь | MPL-2.0, LibreOffice contributors | <https://github.com/LibreOffice/dictionaries> (каталог `ru_RU`) |
| bun | MIT, Copyright Oven / контрибьюторы Bun | <https://github.com/oven-sh/bun> |
| ripgrep | MIT OR Unlicense, Copyright Andrew Gallant | <https://github.com/BurntSushi/ripgrep> |
| bootstrap | лицензии пакетов Termux | <https://github.com/termux/termux-packages> (поле `LICENSE` в `build.sh` каждого пакета) |
| proot | GPL-2.0, Copyright Cédric Vincent, STMicroelectronics | <https://github.com/termux/proot>, текст — `COPYING` |
| talloc | LGPL-3.0-or-later, Copyright Andrew Tridgell, Samba Team | <https://github.com/samba-team/samba> (каталог `lib/talloc`) |
| libandroid-shmem | BSD-3-Clause, Copyright (c) 2013 Sergii Pylypenko, (c) 2017 Fredrik Fornwall | <https://github.com/termux/libandroid-shmem> |
| libc++ | Apache-2.0 с исключением LLVM, Copyright LLVM contributors | <https://github.com/llvm/llvm-project> (каталог `libcxx`) |
| libicu | Unicode License V3, Copyright Unicode, Inc. | <https://github.com/unicode-org/icu>, текст — `LICENSE` |
| pcre2 | BSD-3-Clause (лицензия PCRE2), Philip Hazel / контрибьюторы PCRE2 | <https://github.com/PCRE2Project/pcre2>, текст — `LICENCE` |
| Иконки интерфейса | Apache-2.0 | <https://fonts.google.com/icons> |

Код самого приложения (`app/java/com/spz/octomobile/**`, `tools/**`) — оригинальный,
лицензия MIT, см. `LICENSE`. Лицензия MIT не распространяется на сторонние
бинарники из таблиц выше: у каждого своя.
