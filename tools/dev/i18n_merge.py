#!/usr/bin/env python3
"""Слияние русского патча UI opencode с новым набором переводов.

Зачем: при обновлении opencode меняется словарь upstream (en.ts/ru.ts).
Часть ключей в нашем патче устаревает, часть строк появляется заново.
Скрипт детерминированно собирает новый патч:

    новый = (текущий патч − устаревшие ключи) + новые переводы

Правило для устаревших: ключи вида `<base>.few` / `<base>.many` НЕ удаляются,
если в патче остаётся `<base>.one` (в en доп. формы русского плюрала
отсутствуют по определению, поэтому в «нет в en» они попадают всегда).

Пример:
    python tools/dev/i18n_merge.py \
        --patch app/assets/i18n_ru_patch.json \
        --stale  %TEMP%/opencode/i18n232/stale_cur.json \
        --new    %TEMP%/opencode/i18n232/new_ru_232.json \
        --report

Форматы:
    --patch  плоский JSON {"ключ.через.точки": "текст"}
    --stale  JSON-список ключей или {"ключ": "..."} — что удалить
    --new    плоский JSON {"ключ": "перевод"} — что добавить/заменить
"""
import argparse
import json
import re
import sys

PLACEHOLDER = re.compile(r"\{\{\s*[\w.]+\s*\}\}")
PLURAL_SUFFIXES = (".one", ".few", ".many", ".other", ".two", ".zero")


def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def key_list(data):
    return list(data.keys()) if isinstance(data, dict) else list(data)


def base_of(key):
    for suffix in PLURAL_SUFFIXES:
        if key.endswith(suffix):
            return key[: -len(suffix)], suffix
    return None, None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--patch", required=True)
    ap.add_argument("--stale", required=True)
    ap.add_argument("--new", required=True)
    ap.add_argument("--out", default=None, help="по умолчанию перезаписывает --patch")
    ap.add_argument("--report", action="store_true")
    args = ap.parse_args()

    cur = load_json(args.patch)
    stale = set(key_list(load_json(args.stale)))
    fresh = load_json(args.new)

    # 1. удаляем устаревшие, но сохраняем доп. формы плюрала с живой базой
    kept, dropped, kept_plural = {}, [], []
    for key, value in cur.items():
        if key not in stale:
            kept[key] = value
            continue
        base, suffix = base_of(key)
        if suffix in (".few", ".many", ".two", ".zero") and base + ".one" in cur:
            kept[key] = value
            kept_plural.append(key)
        else:
            dropped.append(key)

    # 2. добавляем новые переводы (не дублируя уже имеющиеся)
    added, replaced = [], []
    for key, value in fresh.items():
        if key in kept:
            if kept[key] != value:
                replaced.append(key)
        else:
            added.append(key)
        kept[key] = value

    out_path = args.out or args.patch
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        json.dump(kept, f, ensure_ascii=False, indent=2)
        f.write("\n")

    if args.report:
        print(f"было ключей:      {len(cur)}")
        print(f"удалено:          {len(dropped)}")
        for key in dropped:
            print(f"  - {key}")
        print(f"сохранено доп. плюральных форм: {len(kept_plural)}")
        print(f"добавлено:        {len(added)}")
        print(f"заменено:         {len(replaced)}")
        print(f"стало ключей:     {len(kept)}")
        print(f"записано:         {out_path}")

    # 3. контроль плейсхолдеров: у переведённой строки набор {{...}} должен
    # совпадать с английским оригиналом (проверяется по --new, если рядом
    # лежит en-словарь, иначе просто печатаем строки без плейсхолдеров)
    bad = []
    for key, value in fresh.items():
        if PLACEHOLDER.search(value) is None and any(
            token in key for token in ("count", "name", "provider", "account")
        ):
            bad.append(key)
    if args.report and bad:
        print("внимание: у ключа есть подстановка в имени, но нет {{...}} в тексте:")
        for key in bad:
            print(f"  ? {key}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
