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

    /*
     * Дубль карточки на экране «Серверы»: инвентарь хоста добавляет свою own-запись
     * (подпись «localhost»), а сохранённый список содержит тот же сервер по URL
     * страницы (http://127.0.0.1:PORT) — экран показывает две карточки одного адреса.
     * Удаляем сохранённые http-записи с тем же loopback-origin, что у текущей страницы
     * (localhost/127.0.0.1/[::1] эквивалентны); записи чужих адресов не трогаем.
     * Список в LS может быть объектом {"0": ...}, а не массивом — обрабатываем обе формы.
     */
    function loopbackOrigin(u) {
        try {
            var x = new URL(String(u));
            var h = x.hostname.toLowerCase();
            if (h === 'localhost' || h === '127.0.0.1' || h === '::1' || h === '[::1]') {
                var port = x.port;
                var def = (x.protocol === 'https:' ? '443' : '80');
                return x.protocol + '//127.0.0.1' + (port && port !== def ? ':' + port : '');
            }
        } catch (e) {
            // не URL — не loopback
        }
        return null;
    }

    function dedupServers() {
        try {
            var origin = loopbackOrigin(location.origin) || location.origin;
            for (var i = 0; i < localStorage.length; i++) {
                var key = localStorage.key(i);
                if (!key || key.indexOf('opencode.global.dat:server') !== 0) {
                    continue;
                }
                var raw = localStorage.getItem(key);
                if (!raw) {
                    continue;
                }
                var data;
                try {
                    data = JSON.parse(raw);
                } catch (e) {
                    continue;
                }
                if (!data || !data.list) {
                    continue;
                }
                var isArr = Array.isArray(data.list);
                var items = [];
                if (isArr) {
                    items = data.list;
                } else {
                    for (var k in data.list) {
                        items.push(data.list[k]);
                    }
                }
                var kept = [];
                var removed = [];
                for (var j = 0; j < items.length; j++) {
                    var item = items[j];
                    var u = item && item.http && item.http.url;
                    if (u && (loopbackOrigin(u) || u) === origin) {
                        removed.push(u);
                        continue;
                    }
                    kept.push(item);
                }
                log('dedup servers: ключ=' + key + ' записей=' + items.length
                    + ' убрано=' + removed.length
                    + (removed.length ? ' (' + removed.join(', ') + ')' : ''));
                if (!removed.length) {
                    continue;
                }
                if (isArr) {
                    data.list = kept;
                } else {
                    var nl = {};
                    for (var m = 0; m < kept.length; m++) {
                        nl[String(m)] = kept[m];
                    }
                    data.list = nl;
                }
                if (data.hostnames) {
                    for (var r = 0; r < removed.length; r++) {
                        delete data.hostnames[removed[r]];
                    }
                }
                localStorage.setItem(key, JSON.stringify(data));
            }
        } catch (e) {
            log('dedup servers failed: ' + e);
        }
    }

    dedupServers();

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
