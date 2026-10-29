/*
 * OC Mobile: встроенный выбор папки проекта для веб-UI opencode.
 *
 * Родной диалог «Открыть проект» листает файловую систему от HOME сервера
 * (/data/user/0/com.ocmobile/files/home) и не показывает /storage/emulated/0.
 * Скрипт даёт два механизма:
 *   1) window.ocmPickProject(path) — программно открыть диалог, подставить путь
 *      и подтвердить выбор (используется после нашего FolderPickerActivity);
 *   2) плавающая кнопка «Папка», открывающая наш нативный пикер.
 */
(function () {
    if (window.__ocmProjectPick) return;
    window.__ocmProjectPick = true;

    function log(msg) {
        try { OCMobile.log('projectpick: ' + msg); } catch (e) { /* нет моста */ }
    }

    function sleep(ms) {
        return new Promise(function (r) { setTimeout(r, ms); });
    }

    function textOf(el) {
        return (el.innerText || el.textContent || '').trim();
    }

    /** Самые вложенные элементы с точно таким текстом (кнопки/пункты меню). */
    function leaves(text) {
        var all = document.querySelectorAll('button, [role="button"], li, a, div, span');
        var out = [];
        for (var i = 0; i < all.length; i++) {
            var el = all[i];
            if (textOf(el) !== text) continue;
            var nested = false;
            for (var j = 0; j < el.children.length; j++) {
                if (textOf(el.children[j]) === text) { nested = true; break; }
            }
            if (!nested) out.push(el);
        }
        return out;
    }

    function clickText(text) {
        var els = leaves(text);
        if (!els.length) return false;
        els[els.length - 1].click();
        return true;
    }

    function dialog() {
        var nodes = document.querySelectorAll('[data-component="dialog-v2"]');
        for (var i = 0; i < nodes.length; i++) {
            if (textOf(nodes[i]).indexOf('Открыть проект') >= 0) return nodes[i];
        }
        return null;
    }

    function pathInput(scope) {
        var ins = (scope || document).querySelectorAll('input');
        for (var i = 0; i < ins.length; i++) {
            var v = ins[i].value || '';
            if (v.charAt(0) === '/') return ins[i];
        }
        return null;
    }

    function setPath(input, path) {
        var setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set;
        setter.call(input, path);
        input.dispatchEvent(new Event('input', { bubbles: true }));
        input.dispatchEvent(new Event('change', { bubbles: true }));
        input.dispatchEvent(new KeyboardEvent('keydown', {
            key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true
        }));
        input.blur();
    }

    function menuOpen(dd) {
        if (!dd) return false;
        var exp = dd.getAttribute('aria-expanded');
        if (exp === 'true') return true;
        // Меню могло остаться открытым от предыдущего действия.
        return leaves('Добавить проект').length > 0;
    }

    async function openDialog() {
        if (dialog()) return true;
        var dd = document.querySelector('[data-component="home-projects-dropdown"]');
        if (dd) {
            if (!menuOpen(dd)) dd.click();
        } else if (!clickText('Все проекты')) {
            log('нет выпадающего списка проектов');
            return false;
        }
        await sleep(450);
        if (!clickText('Добавить проект')) {
            // Меню могло быть закрыто кликом — пробуем ещё раз.
            if (dd) {
                if (!menuOpen(dd)) dd.click();
                await sleep(450);
            }
            if (!clickText('Добавить проект')) {
                log('нет пункта «Добавить проект»');
                return false;
            }
        }
        for (var i = 0; i < 24; i++) {
            await sleep(150);
            if (dialog()) return true;
        }
        log('диалог не открылся');
        return false;
    }

    /** Выбрать папку проекта в UI opencode. Возвращает статус строкой. */
    window.ocmPickProject = async function (path) {
        if (!path) return 'no-path';
        log('start ' + path);
        if (!(await openDialog())) return 'no-dialog';
        var d = dialog();
        var input = pathInput(d);
        if (!input) {
            log('нет поля пути');
            return 'no-input';
        }
        setPath(input, path);
        await sleep(800);
        if (!clickText('Выбрать папку')) {
            log('нет кнопки подтверждения');
            return 'no-confirm';
        }
        await sleep(900);
        log('project added: ' + path);
        return 'ok';
    };

    /** Плавающая кнопка запуска нативного пикера. */
    window.ocmInjectFolderButton = function () {
        if (document.getElementById('ocm-folder-btn')) return;
        if (!document.body) return;
        var b = document.createElement('button');
        b.id = 'ocm-folder-btn';
        b.type = 'button';
        b.textContent = 'Папка';
        b.title = 'Выбрать папку проекта';
        b.style.cssText = 'position:fixed;right:14px;bottom:88px;z-index:2147483000;' +
            'padding:10px 14px;border-radius:999px;border:1px solid #30363d;background:#21262d;' +
            'color:#e6edf3;font:600 13px/1 system-ui,-apple-system,sans-serif;' +
            'box-shadow:0 4px 14px rgba(0,0,0,.45);';
        b.addEventListener('click', function (ev) {
            ev.preventDefault();
            ev.stopPropagation();
            try {
                OCMobile.pickFolder();
            } catch (e) {
                log('pickFolder error ' + e);
            }
        });
        document.body.appendChild(b);
    };

    if (location.protocol === 'http:' || location.protocol === 'https:') {
        if (document.body) window.ocmInjectFolderButton();
        else document.addEventListener('DOMContentLoaded', window.ocmInjectFolderButton);
    }
})();
