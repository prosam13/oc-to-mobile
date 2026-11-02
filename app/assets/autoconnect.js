/*
 * Автоподключение встроенного сервера.
 *
 * Веб-UI opencode при первом открытии показывает экран подключения, если в его
 * хранилище нет записи сервера с паролем: health-проверка GET /api/info уходит
 * без заголовка Authorization, получает 401 и UI считает сервер unauthorized.
 *
 * Приложение знает и адрес, и пароль (prefs), поэтому заполняет этот экран
 * программно: переключает режим на «url + пароль», выставляет значения через
 * нативные сеттеры (Solid слушает input), отправляет форму. После успешной
 * проверки UI сам сохраняет запись сервера, и гейт больше не появляется.
 *
 * Вход: window.OCM_SEED = { url: "http://127.0.0.1:PORT", password: "..." }
 */
(function () {
    if (window.__ocmAutoconnect) {
        return 'dup';
    }
    window.__ocmAutoconnect = true;

    var seed = window.OCM_SEED || {};
    var GATE = '[data-component=connect-server]';

    function log(msg) {
        try {
            if (window.OCMobile && OCMobile.log) {
                OCMobile.log('autoconnect: ' + msg);
            }
        } catch (e) { /* нет моста — молчим */ }
    }

    function sleep(ms) {
        return new Promise(function (r) { setTimeout(r, ms); });
    }

    function gate() {
        return document.querySelector(GATE);
    }

    /*
     * Снимает стиль, который прячет гейт (внедряется приложением в главный документ).
     * Зовём, когда подключение прошло или когда автозаполнение не удалось: иначе
     * пользователь остался бы с пустым экраном вместо формы.
     */
    function showGate() {
        var css = document.getElementById('__ocm_gate_css');
        if (css && css.parentNode) {
            css.parentNode.removeChild(css);
        }
    }

    function findButton(re) {
        var nodes = document.querySelectorAll('button, [role=button], a');
        for (var i = 0; i < nodes.length; i++) {
            var text = (nodes[i].textContent || '').trim();
            if (text && re.test(text)) {
                return nodes[i];
            }
        }
        return null;
    }

    function setValue(el, value) {
        var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
        var desc = Object.getOwnPropertyDescriptor(proto, 'value');
        if (desc && desc.set) {
            desc.set.call(el, value);
        } else {
            el.value = value;
        }
        el.dispatchEvent(new Event('input', { bubbles: true }));
        el.dispatchEvent(new Event('change', { bubbles: true }));
    }

    async function submit() {
        if (!document.querySelector('#server-connect-url')) {
            var toggle = findButton(/password|пароль/i);
            if (!toggle) {
                return 'no-mode-toggle';
            }
            toggle.click();
            await sleep(200);
        }
        var urlEl = document.querySelector('#server-connect-url');
        var passEl = document.querySelector('#server-connect-password');
        if (!urlEl) {
            return 'no-url-field';
        }
        setValue(urlEl, seed.url || '');
        if (passEl) {
            setValue(passEl, seed.password || '');
        }
        await sleep(150);
        var form = urlEl.closest('form') || document.querySelector(GATE + ' form');
        if (form) {
            if (form.requestSubmit) {
                form.requestSubmit();
            } else {
                form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
            }
            return 'submitted';
        }
        var button = document.querySelector(GATE + ' button[type=submit]');
        if (button) {
            button.click();
            return 'clicked';
        }
        return 'no-submit';
    }

    function errorText() {
        var el = document.querySelector('#server-connect-error');
        return el ? (el.textContent || '').trim().slice(0, 200) : 'none';
    }

    (async function () {
        // Страховка: если автозаполнение почему-то зависло, форму всё равно показываем —
        // иначе пользователь останется с пустым экраном (гейт спрятан стилем).
        var safety = setTimeout(showGate, 12000);
        // Экран подключения рендерится асинхронно: ждём его до 10 с.
        for (var i = 0; i < 20 && !gate(); i++) {
            await sleep(500);
        }
        if (!gate()) {
            log('gate not found, already connected');
            showGate();
            clearTimeout(safety);
            return;
        }
        for (var attempt = 0; attempt < 3; attempt++) {
            var step = await submit();
            log('attempt ' + attempt + ': ' + step + ' url=' + (seed.url || '') + ' passSet=' + !!seed.password);
            if (step === 'no-mode-toggle' || step === 'no-url-field' || step === 'no-submit') {
                await sleep(700);
                continue;
            }
            for (var j = 0; j < 20; j++) {
                await sleep(500);
                if (!gate()) {
                    log('connected');
                    showGate();
                    clearTimeout(safety);
                    return;
                }
            }
            log('still on gate, error=' + errorText());
        }
        log('gave up');
        showGate();
        clearTimeout(safety);
    })();

    return 'started';
})();
