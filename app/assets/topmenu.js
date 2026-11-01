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
        ru: { home: 'На стартовую страницу', refresh: 'Обновить', label: 'Меню' },
        en: { home: 'Back to start screen', refresh: 'Refresh', label: 'Menu' }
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
    // Обновление нужно только внешнему серверу: у локального изменения и так
    // приходят событиями от сервера на этом же телефоне.
    if (!local) {
        addItem(T.refresh, function () {
            log('меню: обновление страницы');
            location.reload();
        });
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

    function mount() {
        if (!document.body) return;
        document.body.appendChild(backdrop);
        document.body.appendChild(panel);
        document.body.appendChild(handle);
    }
    if (document.body) {
        mount();
    } else {
        document.addEventListener('DOMContentLoaded', mount);
    }
    log('верхнее меню готово, язык ' + lang + ', внешний ' + !local);
})();
