/*
 * OC to mobile: встроенный выбор папки проекта для веб-UI opencode.
 *
 * Родной диалог «Открыть проект» листает файловую систему от HOME сервера
 * (/data/user/0/com.spz.octomobile/files/home) и не показывает /storage/emulated/0.
 * Поэтому любой тап по «Добавить проект» подменяется нашим FolderPickerActivity,
 * а выбранный путь Java отправляет прямо на локальный сервер (projectPick/openProject).
 *
 * Скрипт подключается из <head> главного документа (transparent через
 * shouldInterceptRequest), поэтому работает с первого же нажатия — инъекция
 * из onPageFinished успевала только ко второму тапу, и первый уходил в родной диалог.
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

    /*
     * Подписи родного интерфейса opencode зависят от его языка, поэтому ищем
     * любой из вариантов: русский и английский. Иначе перехват работал бы
     * только при одной локали opencode.
     */
    var LBL = {
        dialog: ['Открыть проект', 'Open project'],
        add: ['Добавить проект', 'Add project'],
        all: ['Все проекты', 'All projects'],
        confirm: ['Выбрать папку', 'Select folder', 'Choose folder']
    };

    /*
     * Стабильные атрибуты актуального UI (файл index-*.js):
     * 'home-add-project' — кнопка-иконка в шапке (подписи в тексте нет),
     * 'home-add-project-row' — пункт в выпадающем списке проектов.
     * По ним перехват не зависит ни от языка, ни от разметки подписи.
     */
    var ADD_SELECTOR = '[data-action="home-add-project"],[data-action="home-add-project-row"]';
    var DROPDOWN_SELECTOR = '[data-component="home-projects-dropdown"]';

    function hasLabel(text, list) {
        for (var i = 0; i < list.length; i++) {
            if (text.indexOf(list[i]) >= 0) return true;
        }
        return false;
    }

    function clickAny(list) {
        for (var i = 0; i < list.length; i++) {
            if (clickText(list[i])) return true;
        }
        return false;
    }

    function countLeaves(list) {
        var n = 0;
        for (var i = 0; i < list.length; i++) n += leaves(list[i]).length;
        return n;
    }

    function dialog() {
        var nodes = document.querySelectorAll('[data-component="dialog-v2"]');
        for (var i = 0; i < nodes.length; i++) {
            if (hasLabel(textOf(nodes[i]), LBL.dialog)) return nodes[i];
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

    /**
     * На время программного выбора родной диалог opencode невидим:
     * пользователь не должен видеть, как он открывается и закрывается.
     */
    var hideStyle = null;

    function hideDialog() {
        if (hideStyle || !document.head) return;
        hideStyle = document.createElement('style');
        hideStyle.textContent =
            '[data-component="dialog-v2"],[data-slot="dialog-overlay"],[role="dialog"]' +
            '{opacity:0!important;pointer-events:none!important}';
        document.head.appendChild(hideStyle);
    }

    function showDialog() {
        if (!hideStyle) return;
        if (hideStyle.parentNode) hideStyle.parentNode.removeChild(hideStyle);
        hideStyle = null;
    }

    function menuOpen(dd) {
        if (!dd) return false;
        var exp = dd.getAttribute('aria-expanded');
        if (exp === 'true') return true;
        // Меню могло остаться открытым от предыдущего действия.
        return countLeaves(LBL.add) > 0;
    }

    /** Клик по пункту «Добавить проект» — сначала по атрибуту, потом по подписи. */
    function clickAdd() {
        var el = document.querySelector(ADD_SELECTOR);
        if (el) {
            el.click();
            return true;
        }
        return clickAny(LBL.add);
    }

    async function openDialog() {
        if (dialog()) return true;
        var dd = document.querySelector(DROPDOWN_SELECTOR);
        if (dd) {
            if (!menuOpen(dd)) dd.click();
        } else if (!clickAny(LBL.all)) {
            log('нет выпадающего списка проектов');
            return false;
        }
        await sleep(450);
        if (!clickAdd()) {
            // Меню могло быть закрыто кликом — пробуем ещё раз.
            if (dd) {
                if (!menuOpen(dd)) dd.click();
                await sleep(450);
            }
            if (!clickAdd()) {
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

    /**
     * Выбрать папку проекта в UI opencode. Возвращает статус строкой.
     * Резервный путь: основной механизм — Java добавляет проект через API сервера
     * и перезагружает страницу.
     */
    window.ocmPickProject = async function (path) {
        if (!path) return 'no-path';
        pending = false;
        bypass = true;
        hideDialog();
        log('start ' + path);
        try {
            if (!(await openDialog())) return 'no-dialog';
            var d = dialog();
            var input = pathInput(d);
            if (!input) {
                log('нет поля пути');
                return 'no-input';
            }
            setPath(input, path);
            await sleep(800);
            if (!clickAny(LBL.confirm)) {
                log('нет кнопки подтверждения');
                return 'no-confirm';
            }
            await sleep(900);
            log('project added: ' + path);
            return 'ok';
        } finally {
            showDialog();
            bypass = false;
        }
    };

    /** Идёт наш программный сценарий — перехватчик пропускает клики в UI. */
    var bypass = false;
    /** Нативный пикер уже вызван, ждём результат. */
    var pending = false;

    /** Элемент «Добавить проект», в который (или внутрь которого) пришёлся клик. */
    function addProjectHit(target) {
        if (!target || !target.closest) return null;
        var el = target.closest(ADD_SELECTOR);
        if (el) return el;
        var els = [];
        for (var k = 0; k < LBL.add.length; k++) {
            els = els.concat(leaves(LBL.add[k]));
        }
        for (var i = 0; i < els.length; i++) {
            if (els[i] === target || els[i].contains(target)) return els[i];
        }
        return null;
    }

    function startPick(source) {
        if (pending) return;
        pending = true;
        // Страховка, если активность закрылась не через onActivityResult.
        setTimeout(function () { pending = false; }, 60000);
        log('«Добавить проект» (' + source + ') -> нативный выбор папки');
        try {
            OCMobile.pickFolder();
        } catch (e) {
            pending = false;
            log('pickFolder error ' + e);
        }
    }

    // Вместо родного диалога opencode открываем свой пикер: он умеет
    // /storage/emulated/0 и Storage Access Framework.
    document.addEventListener('click', function (ev) {
        if (bypass) return;
        var hit = addProjectHit(ev.target);
        if (!hit) return;
        ev.preventDefault();
        ev.stopPropagation();
        ev.stopImmediatePropagation();
        startPick(hit.getAttribute('data-action') || 'label');
    }, true);

    // Страховка от программных кликов (element.click() без события pointerdown,
    // реактовские обработчики на mousedown, тач-жесты) — перехватываем и это.
    ['pointerdown', 'mousedown', 'touchstart'].forEach(function (type) {
        document.addEventListener(type, function (ev) {
            if (bypass) return;
            if (!addProjectHit(ev.target)) return;
            ev.preventDefault();
            ev.stopPropagation();
            ev.stopImmediatePropagation();
            startPick(type);
        }, true);
    });

    /**
     * Родной диалог всё же открылся (клик прошёл мимо перехвата, например из
     * контекстного меню или по хоткею): подменяем его нашим пикером, чтобы
     * пользователь не остался в диалоге с путём HOME сервера.
     */
    var watchedDialog = null;
    var observer = null;

    function onForeignDialog(node) {
        if (bypass || pending) return;
        if (node === watchedDialog) return;
        watchedDialog = node;
        log('родной диалог открыт без нашего перехвата -> закрываем');
        hideDialog();
        startPick('foreign-dialog');
        // Дадим пользователю вернуться из пикера, затем снимем скрытие.
        setTimeout(function () { showDialog(); watchedDialog = null; }, 4000);
    }

    function watchDialogs() {
        if (observer || !document.body) return;
        observer = new MutationObserver(function () {
            if (bypass || pending) return;
            var nodes = document.querySelectorAll('[data-component="dialog-v2"]');
            for (var i = 0; i < nodes.length; i++) {
                if (hasLabel(textOf(nodes[i]), LBL.dialog)) {
                    onForeignDialog(nodes[i]);
                    return;
                }
            }
        });
        observer.observe(document.body, { childList: true, subtree: true });
    }

    if (document.body) {
        watchDialogs();
    } else {
        document.addEventListener('DOMContentLoaded', watchDialogs);
    }

    /** Возврат из пикера: путь добавляет Java (openProject), здесь — только сброс флага. */
    window.ocmOnFolderPicked = function (path) {
        pending = false;
        watchedDialog = null;
        showDialog();
        log(path ? 'picked ' + path : 'выбор отменён');
    };
})();
