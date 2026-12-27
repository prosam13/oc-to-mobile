/*
 * OC to Mobile: встроенный выбор папки проекта для веб-UI opencode.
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
        // poc 2.6.7: диалог выбора папки — #directory-picker[role="dialog"]
        // с aria-label, атрибутов data-component там больше нет.
        var nodes = document.querySelectorAll(
            '[data-component="dialog-v2"],#directory-picker,[role="dialog"]');
        for (var i = 0; i < nodes.length; i++) {
            var label = nodes[i].getAttribute('aria-label');
            if (label && LBL.dialog.indexOf(label) >= 0) return nodes[i];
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
            '[data-component="dialog-v2"],[data-slot="dialog-overlay"],[role="dialog"],#directory-picker' +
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

    /**
     * Триггер списка проектов. poc 2.6.7: кнопки «Все проекты» с aria-label
     * «Проекты»/«Projects» и aria-expanded (data-component выпадашки нет).
     */
    function projectsTrigger() {
        var dd = document.querySelector(DROPDOWN_SELECTOR);
        if (dd) return dd;
        var btns = document.querySelectorAll('button');
        for (var i = 0; i < btns.length; i++) {
            var label = btns[i].getAttribute('aria-label');
            if (label === 'Проекты' || label === 'Projects') return btns[i];
        }
        for (var j = 0; j < btns.length; j++) {
            if (btns[j].hasAttribute('aria-expanded')
                    && (textOf(btns[j]) === 'Все проекты' || textOf(btns[j]) === 'All projects')) {
                return btns[j];
            }
        }
        return null;
    }

    async function openDialog() {
        if (dialog()) return true;
        var dd = projectsTrigger();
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
        // poc 2.6.7: «Добавить проект» — обычный BUTTON без data-action.
        // Тап может прийтись по иконке (svg/path) или по области кнопки вне
        // текстового span, поэтому поднимаемся по предкам до элемента,
        // чей текст целиком равен подписи (это сама кнопка).
        var node = target;
        for (var depth = 0; node && depth < 8; depth++) {
            var t = textOf(node);
            if (t === 'Добавить проект' || t === 'Add project') return node;
            node = node.parentElement;
        }
        var els = [];
        for (var k = 0; k < LBL.add.length; k++) {
            els = els.concat(leaves(LBL.add[k]));
        }
        for (var i = 0; i < els.length; i++) {
            if (els[i] === target || els[i].contains(target)) return els[i];
        }
        return null;
    }

    /** Родной диалог реально видим (а не скрытое зеркало канваса в DOM). */
    function dialogVisible(d) {
        d = d || dialog();
        if (!d) return false;
        try {
            var cs = getComputedStyle(d);
            return cs.display !== 'none' && cs.visibility !== 'hidden' && cs.pointerEvents !== 'none';
        } catch (e) {
            return true;
        }
    }

    /** Закрыть родной диалог, если он успел открыться под нашим пикером. */
    function closeNativeDialog() {
        showDialog();
        var d = dialog();
        if (!d || !dialogVisible(d)) return false;
        var btns = d.querySelectorAll('button, [role="button"]');
        for (var i = 0; i < btns.length; i++) {
            var t = rawText(btns[i]);
            if (t === 'Отмена' || t === 'Cancel') {
                btns[i].click();
                return true;
            }
        }
        document.dispatchEvent(new KeyboardEvent('keydown', {
            key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true
        }));
        return true;
    }

    function startPick(source) {
        if (pending) return;
        pending = true;
        // Страховка, если активность закрылась не через onActivityResult.
        setTimeout(function () { pending = false; }, 60000);
        log('«Добавить проект» (' + source + ') -> нативный выбор папки');
        try {
            // Прячем родной диалог сразу: если канвас успел его открыть,
            // пользователь не увидит вспышку, пока поднимается наш пикер.
            hideDialog();
            OCMobile.pickFolder();
        } catch (e) {
            pending = false;
            showDialog();
            log('pickFolder error ' + e);
        }
    }

    function rawText(el) {
        return ((el.textContent || '').trim().replace(/\s+/g, ' '));
    }

    function clickableAncestor(el) {
        var node = el;
        for (var depth = 0; node && depth < 6; depth++) {
            var tag = (node.tagName || '').toUpperCase();
            if (tag === 'BUTTON' || tag === 'A' || node.getAttribute('role') === 'button') return node;
            node = node.parentElement;
        }
        return el;
    }

    /**
     * poc 2.6.7: UI рисуется на CANVAS, все pointer-события приходят в канвас,
     * а он по координатам сам находит виджет и программно кликает скрытую
     * кнопку. Если перехват сработает только на click, канвас на pointerdown
     * успевает открыть родной диалог — он мелькает перед нашим пикером.
     * Поэтому ищем кнопку «Добавить проект» по точке касания (прямоугольник
     * зеркальной кнопки в DOM) и перехватываем ещё в capture-фазе, до канваса.
     */
    function addProjectAtPoint(x, y) {
        if (typeof x !== 'number' || typeof y !== 'number') return null;
        var cands = [];
        var sel = document.querySelectorAll(ADD_SELECTOR);
        for (var i = 0; i < sel.length; i++) cands.push(sel[i]);
        for (var k = 0; k < LBL.add.length; k++) {
            var lv = leaves(LBL.add[k]);
            for (var m = 0; m < lv.length; m++) cands.push(lv[m]);
        }
        if (!cands.length) {
            // Зеркало канваса может отдавать текст только в textContent.
            var all = document.querySelectorAll('button,[role="button"],div,span,li,a');
            for (var j = 0; j < all.length && cands.length < 10; j++) {
                var t = rawText(all[j]);
                for (var n = 0; n < LBL.add.length; n++) {
                    if (t === LBL.add[n]) { cands.push(all[j]); break; }
                }
            }
        }
        for (var c = 0; c < cands.length; c++) {
            var node = clickableAncestor(cands[c]);
            var r = node.getBoundingClientRect();
            if (r.width > 0 && x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return node;
        }
        return null;
    }

    function eventPoint(ev) {
        if (typeof ev.clientX === 'number' && typeof ev.clientY === 'number') {
            return { x: ev.clientX, y: ev.clientY };
        }
        var t = (ev.touches && ev.touches[0]) || (ev.changedTouches && ev.changedTouches[0]);
        return t ? { x: t.clientX, y: t.clientY } : null;
    }

    function hitAddProject(ev) {
        var hit = addProjectHit(ev.target);
        if (hit) return hit;
        var pt = eventPoint(ev);
        return pt ? addProjectAtPoint(pt.x, pt.y) : null;
    }

    // Вместо родного диалога opencode открываем свой пикер: он умеет
    // /storage/emulated/0 и Storage Access Framework.
    document.addEventListener('click', function (ev) {
        if (bypass) return;
        var hit = hitAddProject(ev);
        if (!hit) return;
        ev.preventDefault();
        ev.stopPropagation();
        ev.stopImmediatePropagation();
        startPick(hit.getAttribute('data-action') || 'label');
    }, true);

    // Канвас открывает родной диалог уже на pointerdown/pointerup, поэтому
    // перехватываем все фазы жеста в capture (до обработчиков канваса).
    // Страховка нужна и от программных кликов (element.click()).
    ['pointerdown', 'mousedown', 'touchstart', 'pointerup', 'mouseup', 'touchend'].forEach(function (type) {
        document.addEventListener(type, function (ev) {
            if (bypass) return;
            if (!hitAddProject(ev)) return;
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
        if (bypass) return;
        if (node === watchedDialog) return;
        watchedDialog = node;
        // Прячем в любом случае: если наш пикер уже вызван (pending), родной
        // диалог успел открыться раньше него и не должен мелькать поверх.
        hideDialog();
        if (pending) return;
        log('родной диалог открыт без нашего перехвата -> закрываем');
        startPick('foreign-dialog');
        // Дадим пользователю вернуться из пикера, затем снимем скрытие.
        setTimeout(function () { if (!pending) showDialog(); watchedDialog = null; }, 4000);
    }

    function watchDialogs() {
        if (observer || !document.body) return;
        observer = new MutationObserver(function () {
            if (bypass) return;
            var d = dialog();
            if (d && dialogVisible(d)) onForeignDialog(d);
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
        var cancelledForeign = !path && !!watchedDialog;
        pending = false;
        watchedDialog = null;
        if (cancelledForeign) {
            // Выбор отменён: вернуть экран как до тапа, а не оставлять
            // всплывший родной диалог с путём HOME сервера.
            closeNativeDialog();
        }
        showDialog();
        log(path ? 'picked ' + path : 'выбор отменён');
    };
})();
