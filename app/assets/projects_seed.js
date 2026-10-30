/*
 * OC to mobile: подстановка проектов сервера в localStorage веб-интерфейса opencode.
 *
 * Зачем. Список проектов в opencode — клиентский: он лежит в localStorage
 * (ключ `opencode.global.dat:server`, поля `projects` — карта «scope → массив
 * {worktree}», `usedProjectIDs` — карта «scope → массив id», `lastProjectID` —
 * карта «scope → id»), а сервер лишь регистрирует проект побочным эффектом
 * scoped-запроса. localStorage привязан к origin, поэтому на новом устройстве
 * или при подключении к другому серверу список пуст, хотя сервер проекты знает.
 *
 * Формат взят из схемы состояния бандла 2.2.4 (health-*.js):
 * `projects: Record(scope, Array({worktree}))` — у проекта ТОЛЬКО worktree,
 * `usedProjectIDs: Record(scope, string[])`, `lastProjectID: Record(scope, string)`.
 * Идентификатор проекта — его id из `GET /api/project` (sha1 каталога).
 *
 * Удалённые проекты. В интерфейсе «удалить проект» — это `hide()`: id убирается
 * из usedProjectIDs, на сервере проект остаётся и продолжает приходить
 * в `GET /api/project`. Поэтому помним, какие id добавили МЫ (`ocm.seed.added`):
 * если такой id пропал из usedProjectIDs — пользователь его удалил, пишем
 * надгробие в `ocm.seed.removed` и больше не возвращаем. Проекты, которых
 * мы не добавляли, не трогаем вовсе.
 *
 * Почему именно в <head>. Стор читается при инициализации приложения и живёт
 * в памяти; на pagehide/visibilitychange он сбрасывает своё состояние
 * (flushAll), затирая любые наши записи, сделанные после загрузки страницы.
 * Единственный работающий момент — до старта скриптов приложения.
 *
 * Scope. canonicalLocalServer — это URL сервера, с которого загружен интерфейс
 * (мы всегда грузим UI прямо с подключённого сервера), поэтому
 * fromServerKey(key, canonical) === 'local' и нужный scope всегда 'local'.
 *
 * Маркер __OCM_PROJECTS__ заменяется на JSON-массив [{worktree, id}]
 * в MainActivity.interceptMainDocument(); при пустом списке скрипт не внедряется.
 */
(function () {
    try {
        var SEED = __OCM_PROJECTS__;
        var KEY = 'opencode.global.dat:server';
        var ADDED_KEY = 'ocm.seed.added';
        var TOMB_KEY = 'ocm.seed.removed';
        var LEGACY_SEEN_KEY = 'ocm.seed.seen';
        if (!SEED || !SEED.length) return;

        function readList(key) {
            try {
                var v = JSON.parse(localStorage.getItem(key) || '[]');
                return Object.prototype.toString.call(v) === '[object Array]' ? v : [];
            } catch (e) {
                return [];
            }
        }

        var raw = localStorage.getItem(KEY);
        var state = null;
        if (raw) {
            try { state = JSON.parse(raw); } catch (e) { state = null; }
        }
        if (!state || typeof state !== 'object') {
            state = { list: [], hidden: {}, projects: {}, lastProjectID: {}, usedProjectIDs: {} };
        }
        if (!state.projects || typeof state.projects !== 'object') state.projects = {};
        if (!state.lastProjectID || typeof state.lastProjectID !== 'object') state.lastProjectID = {};
        if (!state.usedProjectIDs || typeof state.usedProjectIDs !== 'object') state.usedProjectIDs = {};

        var current = state.projects['local'];
        if (!current || !current.length || typeof current !== 'object') current = [];

        var used = state.usedProjectIDs['local'];
        if (!used || typeof used !== 'object') used = [];

        var addedIds = readList(ADDED_KEY);
        var tombs = readList(TOMB_KEY);

        // Одноразовая миграция с первой версии seed: там «виденными» считались
        // все проекты, из-за чего исчезновение id (миграция схемы, обрезка списка)
        // принималось за удаление. Сбрасываем ложные надгробия.
        if (localStorage.getItem(LEGACY_SEEN_KEY) !== null && localStorage.getItem(ADDED_KEY) === null) {
            addedIds = used.slice();
            tombs = [];
            try { localStorage.removeItem(LEGACY_SEEN_KEY); } catch (e) { }
        }

        // id, который добавили мы, пропал из usedProjectIDs — проект удалили в UI.
        for (var a = 0; a < addedIds.length; a++) {
            var addedId = addedIds[a];
            if (used.indexOf(addedId) < 0 && tombs.indexOf(addedId) < 0) {
                tombs.push(addedId);
            }
        }

        var added = 0;
        var skipped = 0;
        for (var i = 0; i < SEED.length; i++) {
            var item = SEED[i];
            if (!item || !item.worktree) continue;
            if (item.id && tombs.indexOf(item.id) >= 0) { skipped++; continue; }
            var exists = false;
            for (var j = 0; j < current.length; j++) {
                if (current[j] && current[j].worktree === item.worktree) { exists = true; break; }
            }
            // В схеме 2.2.4 у проекта только worktree: лишние поля не проходят
            // проверку схемы и стор откатывается к дефолту.
            if (!exists) { current.push({ worktree: item.worktree }); added++; }
            if (item.id) {
                if (used.indexOf(item.id) < 0) used.push(item.id);
                if (addedIds.indexOf(item.id) < 0) addedIds.push(item.id);
            }
        }

        state.projects['local'] = current;
        state.usedProjectIDs['local'] = used;
        if (!state.lastProjectID['local'] && SEED[0].id) {
            state.lastProjectID['local'] = SEED[0].id;
        }
        // Бандлы до 2.2.x держат выбранный проект в `lastProject` (scope → путь),
        // 2.2.4 — в `lastProjectID` (scope → id). Пишем оба: лишнее поле схема
        // отбрасывает сама, а старый интерфейс без него не выбирает проект.
        if (!state.lastProject || typeof state.lastProject !== 'object') state.lastProject = {};
        if (!state.lastProject['local'] && current.length) {
            state.lastProject['local'] = current[0].worktree;
        }
        localStorage.setItem(KEY, JSON.stringify(state));
        localStorage.setItem(ADDED_KEY, JSON.stringify(addedIds));
        localStorage.setItem(TOMB_KEY, JSON.stringify(tombs));

        if (window.OCMobile && window.OCMobile.log) {
            window.OCMobile.log('projects seed: +' + added + ', удалённых пропущено ' + skipped
                + ', всего ' + current.length);
        }
    } catch (e) {
        if (window.OCMobile && window.OCMobile.log) {
            window.OCMobile.log('projects seed failed: ' + e);
        }
    }
})();
