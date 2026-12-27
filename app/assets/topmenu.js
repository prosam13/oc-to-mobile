/*
 * Верхнее меню оболочки поверх веб-интерфейса opencode.
 *
 * Зачем: у телефона нет автоматического обновления изменений, сделанных на
 * компьютере, поэтому нужен ручной «Обновить». А вернуться на стартовый экран
 * из открытой сессии иначе можно только системной кнопкой «Назад».
 *
 * Вызов: полупрозрачный язычок по центру вверху — тап открывает меню,
 * свайп вниз по язычку выдвигает его. Остальная площадь экрана остаётся
 * под прокрутку opencode.
 */
(function () {
    if (window.__ocmTopMenu) return;
    window.__ocmTopMenu = true;

    var OCM = window.OCMobile;
    function log(msg) {
        if (OCM && OCM.log) OCM.log('menu: ' + msg);
    }
    if (!OCM) {
        log('нет моста OCMobile, меню не активно');
        return;
    }

    var S = {
        ru: {
            home: 'На стартовую страницу',
            refresh: 'Обновить',
            label: 'Меню',
            reload: 'Перезагрузить интерфейс',
            projectFolder: 'Папка проекта',
            limitDismiss: 'Убрать сообщение о лимите',
            stuckTitle: 'Интерфейс не отвечает',
            stuckHint: 'Ответ отправлен, но сервер молчит. Перезагрузить?',
            reloadBtn: 'Перезагрузить',
            later: 'Позже'
        },
        en: {
            home: 'Back to start screen',
            refresh: 'Refresh',
            label: 'Menu',
            reload: 'Reload interface',
            projectFolder: 'Project folder',
            limitDismiss: 'Dismiss limit message',
            stuckTitle: 'Interface is not responding',
            stuckHint: 'The reply was sent but the server is silent. Reload?',
            reloadBtn: 'Reload',
            later: 'Later'
        }
    };
    var lang = '';
    try {
        lang = String(OCM.uiLang() || '');
    } catch (e) {
        lang = '';
    }
    var T = S[lang === 'ru' ? 'ru' : 'en'];

    var local = true;
    try {
        local = !!OCM.isLocalServer();
    } catch (e) {
        local = true;
    }

    var HANDLE_H = 18;
    var OPEN_AT = 26;

    // Язычок: тонкая полоска вверху по центру.
    var handle = document.createElement('div');
    handle.setAttribute('aria-label', T.label);
    handle.style.cssText = [
        'position:fixed',
        'top:0',
        'left:50%',
        'transform:translateX(-50%)',
        'width:84px',
        'height:' + HANDLE_H + 'px',
        'display:flex',
        'align-items:flex-start',
        'justify-content:center',
        'z-index:2147483002',
        'touch-action:none',
        'cursor:pointer'
    ].join(';');

    var pill = document.createElement('div');
    pill.style.cssText = [
        'width:44px',
        'height:4px',
        'margin-top:5px',
        'border-radius:999px',
        'background:rgba(230,237,243,.35)',
        'box-shadow:0 1px 3px rgba(0,0,0,.45)',
        'transition:background .15s ease, width .15s ease'
    ].join(';');
    handle.appendChild(pill);

    // Затемнение под меню.
    var backdrop = document.createElement('div');
    backdrop.style.cssText = [
        'position:fixed',
        'inset:0',
        'background:rgba(0,0,0,.4)',
        'opacity:0',
        'pointer-events:none',
        'transition:opacity .18s ease',
        'z-index:2147483000'
    ].join(';');

    // Само меню: выезжает сверху.
    var panel = document.createElement('div');
    panel.style.cssText = [
        'position:fixed',
        'top:0',
        'left:0',
        'right:0',
        'transform:translateY(-100%)',
        'transition:transform .22s ease',
        'background:#161b22',
        'border-bottom:1px solid rgba(230,237,243,.12)',
        'border-radius:0 0 16px 16px',
        'padding:calc(12px + env(safe-area-inset-top)) 12px 12px',
        'box-shadow:0 10px 28px rgba(0,0,0,.45)',
        'z-index:2147483001',
        'font-family:system-ui,-apple-system,sans-serif'
    ].join(';');

    function addItem(text, onClick) {
        var b = document.createElement('button');
        b.textContent = text;
        b.style.cssText = [
            'display:block',
            'width:100%',
            'padding:13px 14px',
            'margin:0 0 8px',
            'font-size:15px',
            'text-align:left',
            'color:#e6edf3',
            'background:transparent',
            'border:0',
            'border-radius:11px',
            'cursor:pointer',
            'font-family:inherit'
        ].join(';');
        b.addEventListener('pointerdown', function (e) {
            b.style.background = 'rgba(230,237,243,.12)';
            e.stopPropagation();
        });
        b.addEventListener('pointerup', function () {
            b.style.background = 'transparent';
        });
        b.addEventListener('click', function (e) {
            e.stopPropagation();
            close();
            onClick();
        });
        panel.appendChild(b);
    }

    addItem(T.home, function () {
        log('меню: на стартовую');
        OCM.showServers();
    });
    // Перезагрузка страницы нужна в двух случаях: у внешнего сервера изменения
    // с компьютера приходят только по «Обновить», а у любого сервера это
    // единственный выход из залипшего окна запроса (см. watchdog ниже).
    addItem(local ? T.reload : T.refresh, function () {
        log('меню: перезагрузка страницы');
        location.reload();
    });
    // Выбор папки проекта. В UI 2.6.7 (Rune/canvas) кнопка «Добавить проект»
    // рисуется на canvas: DOM-перехват projectpick.js её не видит, а родной
    // диалог листает только HOME сервера и не показывает /storage/emulated/0.
    // Поэтому папку выбирает наш FolderPickerActivity, а проект регистрирует
    // Java на сервере (openProject: /api/fs/list + /api/location) и
    // перезагружает интерфейс. Только для локального сервера: путь телефона
    // внешнему серверу не виден.
    if (local) {
        addItem(T.projectFolder, function () {
            log('меню: выбор папки проекта');
            try {
                OCM.pickFolder();
            } catch (e) {
                log('меню: pickFolder недоступен (' + e + ')');
            }
        });
    }
    addItem(T.limitDismiss, dismissLimit);

    /*
     * Баннер «Достигнут бесплатный лимит».
     *
     * В UI opencode 2.3.x панель лимита подставляется ВМЕСТО поля ввода
     * (region.tsx: fallback у composer), а не рисуется поверх него. Состояние
     * «лимит исчерпан» живёт в localStorage (`opencode.global.dat:free-limit`,
     * {"resetAt":epoch}) и проставляется по событию session.step.failed с
     * type=provider.free-limit. Штатной кнопки закрытия у панели нет — если
     * лимит уже не мешает (другой провайдер, другой день, сброс на сервере),
     * она всё равно висит и не даёт печатать.
     *
     * Поэтому: на старте гасим сохранённое состояние (панель не всплывает из
     * прошлых ошибок) и добавляем в панель кнопку «×», которая чистит
     * состояние и перезагружает страницу — композер возвращается.
     */
    var LIMIT_KEY = 'opencode.global.dat:free-limit';
    var LIMIT_SEL = '[data-component="session-free-limit"]';

    function clearLimitState() {
        try {
            if (window.localStorage) {
                window.localStorage.setItem(LIMIT_KEY, JSON.stringify({ resetAt: null }));
            }
        } catch (e) {
            log('лимит: не удалось сбросить состояние (' + e + ')');
        }
    }

    function dismissLimit() {
        log('лимит: сброс баннера и перезагрузка');
        clearLimitState();
        location.reload();
    }

    clearLimitState();

    function decorateLimit() {
        var el = document.querySelector(LIMIT_SEL);
        if (!el || el.__ocmLimitButton) return;
        el.__ocmLimitButton = true;
        try {
            if (window.getComputedStyle(el).position === 'static') {
                el.style.position = 'relative';
            }
        } catch (e) {
            el.style.position = 'relative';
        }
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.textContent = '×';
        btn.setAttribute('aria-label', T.limitDismiss);
        btn.style.cssText = [
            'position:absolute',
            'top:4px',
            'right:4px',
            'width:30px',
            'height:30px',
            'padding:0',
            'font-size:18px',
            'line-height:1',
            'font-family:inherit',
            'color:#9fb0c0',
            'background:rgba(230,237,243,.08)',
            'border:0',
            'border-radius:999px',
            'cursor:pointer',
            'z-index:1'
        ].join(';');
        btn.addEventListener('click', function (e) {
            e.stopPropagation();
            e.preventDefault();
            dismissLimit();
        });
        el.appendChild(btn);
        log('лимит: добавлена кнопка закрытия');
    }

    var limitObserver = null;
    function watchLimit() {
        decorateLimit();
        if (limitObserver || typeof MutationObserver !== 'function' || !document.body) return;
        limitObserver = new MutationObserver(decorateLimit);
        limitObserver.observe(document.body, { childList: true, subtree: true });
    }

    // Диалоги opencode (Kobalte DismissableLayer) закрываются «нажатием мимо».
    // На Android тап по пункту меню «Удалить…» срабатывает на touchend, а браузер
    // следом синтезирует mousedown/mouseup/click по тем же координатам — уже по
    // только что смонтированному оверлею диалога. Диалог закрывается через ~20 мс
    // и «мелькает». Гасим такие синтетические события в первые полсекунды жизни
    // диалога; настоящий тап мимо приходит позже и работает как раньше.
    var DIALOG_OVERLAY = '[data-component="dialog-overlay"]';
    var DIALOG_CONTENT = '[data-component="dialog-content"],[role="dialog"]';
    var lastDialogMount = 0;
    var lastTouchEnd = 0;
    var dialogWatch = null;

    function noteDialogMount(node) {
        if (!node || node.nodeType !== 1) return;
        if (node.matches && node.matches(DIALOG_OVERLAY)) {
            lastDialogMount = Date.now();
            return;
        }
        if (node.querySelector && node.querySelector(DIALOG_OVERLAY)) {
            lastDialogMount = Date.now();
        }
    }

    function guardDialogDismiss(e) {
        if (!lastDialogMount || Date.now() - lastDialogMount > 500) return;
        if (!lastTouchEnd || Date.now() - lastTouchEnd > 500) return;
        var t = e.target;
        if (!t || !t.closest) return;
        if (t.closest(DIALOG_CONTENT)) return;
        if (!t.closest(DIALOG_OVERLAY)) return;
        e.preventDefault();
        e.stopImmediatePropagation();
        log('диалог: погашено синтетическое ' + e.type);
    }

    function watchDialogs() {
        if (dialogWatch || typeof MutationObserver !== 'function' || !document.body) return;
        dialogWatch = new MutationObserver(function (muts) {
            for (var i = 0; i < muts.length; i++) {
                var nodes = muts[i].addedNodes;
                for (var j = 0; j < nodes.length; j++) noteDialogMount(nodes[j]);
            }
        });
        dialogWatch.observe(document.body, { childList: true, subtree: true });
        ['mousedown', 'mouseup', 'click'].forEach(function (type) {
            document.addEventListener(type, guardDialogDismiss, true);
        });
        ['touchend', 'pointerup'].forEach(function (type) {
            document.addEventListener(type, function () { lastTouchEnd = Date.now(); }, true);
        });
        log('защита диалогов включена');
    }

    var opened = false;
    function open() {
        if (opened) return;
        opened = true;
        panel.style.transform = 'translateY(0)';
        backdrop.style.opacity = '1';
        backdrop.style.pointerEvents = 'auto';
        pill.style.background = 'rgba(230,237,243,.6)';
        pill.style.width = '52px';
        log('меню открыто');
    }
    function close() {
        if (!opened) return;
        opened = false;
        panel.style.transform = 'translateY(-100%)';
        backdrop.style.opacity = '0';
        backdrop.style.pointerEvents = 'none';
        pill.style.background = 'rgba(230,237,243,.35)';
        pill.style.width = '44px';
    }

    backdrop.addEventListener('click', close);

    // Тяга по язычку: тап — переключение, свайп вниз — открытие.
    var startY = 0;
    var dragging = false;
    var moved = 0;
    handle.addEventListener('pointerdown', function (e) {
        dragging = true;
        startY = e.clientY;
        moved = 0;
        if (handle.setPointerCapture) {
            try {
                handle.setPointerCapture(e.pointerId);
            } catch (err) {
                // старые WebView — без захвата указателя
            }
        }
    });
    handle.addEventListener('pointermove', function (e) {
        if (!dragging) return;
        moved = e.clientY - startY;
        if (moved > 0 && !opened) {
            var shift = Math.min(moved, 160);
            panel.style.transform = 'translateY(calc(-100% + ' + shift + 'px))';
        }
    });
    handle.addEventListener('pointerup', function (e) {
        if (!dragging) return;
        dragging = false;
        var dy = e.clientY - startY;
        if (dy > OPEN_AT) {
            panel.style.transform = 'translateY(0)';
            open();
        } else {
            panel.style.transform = 'translateY(-100%)';
            if (opened) {
                close();
            } else {
                open();
            }
        }
    });
    handle.addEventListener('pointercancel', function () {
        dragging = false;
        if (!opened) panel.style.transform = 'translateY(-100%)';
    });

    /*
     * Страховка от залипших окон запроса opencode.
     *
     * В UI opencode 2.2.5 ответ на блок вопроса/разрешения уходит запросом
     * POST /session/{id}/form/{id}/reply, и окно сразу переходит в состояние
     * sending: все кнопки, включая закрытие, гаснут, фон темнеет. Если запрос
     * не завершается (нет ни успеха, ни ошибки), окно замирает навсегда —
     * выйти можно только вернувшись на стартовый экран (перезагрузка страницы).
     *
     * Здесь мы оборачиваем fetch: пока такой запрос висит дольше STUCK_MS,
     * поверх экрана показывается полоска с кнопкой «Перезагрузить».
     */
    var STUCK_MS = 15000;
    var pendingReplies = 0;
    var stuckTimer = null;
    var chip = null;
    var chipDismissed = false;

    function isReplyRequest(url, method) {
        var m = String(method || 'GET').toUpperCase();
        if (m === 'GET' || m === 'HEAD' || m === 'OPTIONS') return false;
        return /(form|permission|question)\/[^\/?#]+\/(reply|cancel|answer|respond)/.test(String(url || ''));
    }

    function hideChip() {
        if (chip && chip.parentNode) {
            chip.parentNode.removeChild(chip);
        }
        chip = null;
    }

    function showChip() {
        if (chip) return;
        log('ответ на запрос не завершился за ' + STUCK_MS + ' мс');
        chip = document.createElement('div');
        chip.setAttribute('role', 'alert');
        chip.style.cssText = [
            'position:fixed',
            'left:12px',
            'right:12px',
            'bottom:calc(16px + env(safe-area-inset-bottom))',
            'z-index:2147483003',
            'box-sizing:border-box',
            'padding:12px 14px',
            'border:1px solid rgba(230,237,243,.16)',
            'border-radius:14px',
            'background:#161b22',
            'box-shadow:0 10px 28px rgba(0,0,0,.55)',
            'font-family:system-ui,-apple-system,sans-serif',
            'color:#e6edf3'
        ].join(';');

        var title = document.createElement('div');
        title.textContent = T.stuckTitle;
        title.style.cssText = 'font-size:14px;font-weight:600;margin:0 0 4px';
        chip.appendChild(title);

        var hint = document.createElement('div');
        hint.textContent = T.stuckHint;
        hint.style.cssText = 'font-size:12.5px;line-height:1.35;color:#9fb0c0;margin:0 0 10px';
        chip.appendChild(hint);

        var row = document.createElement('div');
        row.style.cssText = 'display:flex;gap:8px';

        var reloadBtn = document.createElement('button');
        reloadBtn.textContent = T.reloadBtn;
        reloadBtn.style.cssText = [
            'flex:1',
            'padding:11px 14px',
            'font-size:14px',
            'font-weight:600',
            'font-family:inherit',
            'color:#fff',
            'background:#1f6feb',
            'border:0',
            'border-radius:10px',
            'cursor:pointer'
        ].join(';');
        reloadBtn.addEventListener('click', function (e) {
            e.stopPropagation();
            log('перезагрузка из полоски');
            location.reload();
        });
        row.appendChild(reloadBtn);

        var laterBtn = document.createElement('button');
        laterBtn.textContent = T.later;
        laterBtn.style.cssText = [
            'padding:11px 14px',
            'font-size:14px',
            'font-family:inherit',
            'color:#e6edf3',
            'background:rgba(230,237,243,.1)',
            'border:0',
            'border-radius:10px',
            'cursor:pointer'
        ].join(';');
        laterBtn.addEventListener('click', function (e) {
            e.stopPropagation();
            chipDismissed = true;
            hideChip();
        });
        row.appendChild(laterBtn);

        chip.appendChild(row);

        if (document.body) document.body.appendChild(chip);
    }

    function armStuckTimer() {
        if (stuckTimer !== null) return;
        stuckTimer = setTimeout(function () {
            stuckTimer = null;
            if (pendingReplies > 0 && !chipDismissed) showChip();
        }, STUCK_MS);
    }

    function clearStuckTimer() {
        if (stuckTimer !== null) {
            clearTimeout(stuckTimer);
            stuckTimer = null;
        }
    }

    function trackReply() {
        pendingReplies++;
        if (pendingReplies === 1) {
            chipDismissed = false;
            armStuckTimer();
        }
        var done = false;
        return function () {
            if (done) return;
            done = true;
            pendingReplies = Math.max(0, pendingReplies - 1);
            if (pendingReplies === 0) {
                clearStuckTimer();
                hideChip();
            }
        };
    }

    if (!window.__ocmFetchTracked && typeof window.fetch === 'function') {
        window.__ocmFetchTracked = true;
        var origFetch = window.fetch;
        window.fetch = function (input, init) {
            var url = typeof input === 'string' ? input : (input && input.url) || '';
            var method = (init && init.method) || (input && input.method) || 'GET';
            if (!isReplyRequest(url, method)) {
                return origFetch.apply(this, arguments);
            }
            var finish = trackReply();
            var result;
            try {
                result = origFetch.apply(this, arguments);
            } catch (e) {
                finish();
                throw e;
            }
            if (result && typeof result.then === 'function') {
                result.then(finish, finish);
            } else {
                finish();
            }
            return result;
        };
        log('контроль ответов включён');
    }

    function mount() {
        if (!document.body) return;
        document.body.appendChild(backdrop);
        document.body.appendChild(panel);
        document.body.appendChild(handle);
        watchLimit();
        watchDialogs();
    }
    if (document.body) {
        mount();
    } else {
        document.addEventListener('DOMContentLoaded', mount);
    }
    log('верхнее меню готово, язык ' + lang + ', внешний ' + !local);
})();
