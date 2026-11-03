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
 * Маркер __OCM_PENDING__ — путь проекта, который пользователь только что добавил
 * через системный пикер (или ""): он ставится первым в списке и становится
 * активным, чтобы приложение сразу открыло его.
 */
(function () {
    try {
        var SEED = __OCM_PROJECTS__;
        var PENDING = String(__OCM_PENDING__ || '');
        var KEY = 'opencode.global.dat:server';
        var ADDED_KEY = 'ocm.seed.added';
        var TOMB_KEY = 'ocm.seed.removed';
        var KNOWN_KEY = 'ocm.seed.known';
        var PATH_TOMB_KEY = 'ocm.seed.removed.paths';
        var PATH_KNOWN_KEY = 'ocm.seed.known.paths';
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
        if (!state.recentlyClosed || typeof state.recentlyClosed !== 'object') state.recentlyClosed = {};

        // «Закрытые» проекты (пункт «Закрыть» в меню строки) бандлы до 2.2.x
        // держат в recentlyClosed: из projects они удаляются, а в надгробия
        // не попадают — без этой проверки seed возвращал их при следующем
        // запуске, и пользователь видел «удалённые» проекты снова.
        var closedPaths = state.recentlyClosed['local'];
        if (!closedPaths || typeof closedPaths !== 'object') closedPaths = [];

        var current = state.projects['local'];
        if (!current || !current.length || typeof current !== 'object') current = [];

        // Только что выбранный проект показываем первым: интерфейс открывает
        // последний проект из списка и берёт его в работу.
        var pendingItem = null;
        if (PENDING) {
            for (var pu = 0; pu < current.length; pu++) {
                if (current[pu] && current[pu].worktree === PENDING) { pendingItem = current[pu]; break; }
            }
            if (pendingItem) {
                var rest = [];
                for (var pr = 0; pr < current.length; pr++) {
                    if (current[pr] !== pendingItem) rest.push(current[pr]);
                }
                current = [pendingItem].concat(rest);
            }
        }

        // Закрытый проект мог вернуться в список прежними версиями seed
        // (они не смотрели на recentlyClosed). Вычищаем такие записи:
        // то, что пользователь закрыл, не должно висеть в меню.
        if (closedPaths.length) {
            var keptCurrent = [];
            for (var rq = 0; rq < current.length; rq++) {
                var itemPath = current[rq] && current[rq].worktree;
                if (itemPath && closedPaths.indexOf(itemPath) >= 0) continue;
                keptCurrent.push(current[rq]);
            }
            if (keptCurrent.length !== current.length) current = keptCurrent;
        }

        var used = state.usedProjectIDs['local'];
        if (!used || typeof used !== 'object') used = [];

        var addedIds = readList(ADDED_KEY);
        var tombs = readList(TOMB_KEY);
        var known = readList(KNOWN_KEY);
        var tombPaths = readList(PATH_TOMB_KEY);
        var knownPaths = readList(PATH_KNOWN_KEY);

        // Одноразовая миграция с первой версии seed: там «виденными» считались
        // все проекты, из-за чего исчезновение id (миграция схемы, обрезка списка)
        // принималось за удаление. Сбрасываем ложные надгробия.
        if (localStorage.getItem(LEGACY_SEEN_KEY) !== null && localStorage.getItem(ADDED_KEY) === null) {
            addedIds = used.slice();
            tombs = [];
            try { localStorage.removeItem(LEGACY_SEEN_KEY); } catch (e) { }
        }

        // Снимок «что было в usedProjectIDs в прошлый раз». Первый запуск новой
        // версии: known ещё нет — берём used и добавленные нами ранее.
        if (!known.length && addedIds.length) {
            known = used.concat(addedIds);
        }

        // Проект был в списке и пропал — пользователь удалил его в интерфейсе.
        // Раньше надгробия ставились только для добавленных нами id, поэтому
        // проекты, пришедшие из самого интерфейса, после удаления возвращались.
        if (used.length === 0 && known.length > 0) {
            // Пустой usedProjectIDs — это не «удалили всё», а сброс/миграция
            // состояния: иначе весь список разом стал бы надгробиями.
            known = [];
        } else {
            for (var k = 0; k < known.length; k++) {
                var knownId = known[k];
                if (used.indexOf(knownId) < 0 && tombs.indexOf(knownId) < 0) {
                    tombs.push(knownId);
                }
            }
        }

        // Вернули вручную (добавили через «Добавить проект») — снимаем надгробие.
        var kept = [];
        for (var t = 0; t < tombs.length; t++) {
            if (used.indexOf(tombs[t]) < 0) kept.push(tombs[t]);
        }
        tombs = kept;
        // Старые сборки opencode вообще не ведут usedProjectIDs (список живёт
        // только в projects как массив путей). Если поле пустое, а надгробий
        // накопилось много — это тот самый случай, id-надгробия там бесполезны.
        if (used.length === 0 && tombs.length) tombs = [];

        // Вторая ось учёта — пути. Нужна для бандлов до 2.2.x: там удаление
        // проекта убирает его из projects[scope], а usedProjectIDs не меняется.
        var currentPaths = [];
        for (var cp = 0; cp < current.length; cp++) {
            if (current[cp] && current[cp].worktree) currentPaths.push(current[cp].worktree);
        }
        if (knownPaths.length && currentPaths.length === 0) {
            // Пустой список путей — сброс состояния, а не «удалили все проекты».
            knownPaths = [];
        } else {
            for (var kp = 0; kp < knownPaths.length; kp++) {
                var knownPath = knownPaths[kp];
                if (currentPaths.indexOf(knownPath) < 0 && tombPaths.indexOf(knownPath) < 0) {
                    tombPaths.push(knownPath);
                }
            }
        }
        var keptPaths = [];
        for (var tp = 0; tp < tombPaths.length; tp++) {
            if (currentPaths.indexOf(tombPaths[tp]) < 0) keptPaths.push(tombPaths[tp]);
        }
        tombPaths = keptPaths;

        // «Закрыть» — это удаление проекта: путь остаётся в recentlyClosed только
        // до тех пор, пока проект не откроют снова, а интерфейс чистит этот
        // список сам (open() убирает запись). Без надгробия закрытый проект
        // возвращался, как только recentlyClosed оказывался пуст.
        for (var rc = 0; rc < closedPaths.length; rc++) {
            if (closedPaths[rc] && tombPaths.indexOf(closedPaths[rc]) < 0) {
                tombPaths.push(closedPaths[rc]);
            }
        }

        // Каталоги, которые сервер знает, но в которых нет ни одной сессии: это
        // не проекты пользователя, а побочный эффект scoped-запросов (медиа-папки,
        // служебные каталоги). Не добавляем их и вычищаем из уже накопленного
        // списка — иначе они висят в меню как «удалённые» проекты.
        var emptyPaths = __OCM_EMPTY__;
        if (!emptyPaths || typeof emptyPaths !== 'object') emptyPaths = [];
        if (emptyPaths.length) {
            var cleanedCurrent = [];
            for (var ec = 0; ec < current.length; ec++) {
                var ecPath = current[ec] && current[ec].worktree;
                if (ecPath && emptyPaths.indexOf(ecPath) >= 0) continue;
                cleanedCurrent.push(current[ec]);
            }
            if (cleanedCurrent.length !== current.length) current = cleanedCurrent;
        }

        // Внутренние каталоги приложения и корень ФС проектами не являются:
        // они попадали в /api/project побочным эффектом scoped-запросов
        // (регистрация проекта — это просто запрос с location[directory]),
        // и пользователь видел их в меню как «удалённые» проекты.
        function isInternal(p) {
            if (!p || p === '/') return true;
            return p.indexOf('/data/user/0/') === 0 || p.indexOf('/data/data/') === 0;
        }

        var droppedInternal = 0;
        var cleaned = [];
        for (var c = 0; c < current.length; c++) {
            if (current[c] && current[c].worktree && !isInternal(current[c].worktree)) {
                cleaned.push(current[c]);
            } else {
                droppedInternal++;
            }
        }
        if (droppedInternal) current = cleaned;

        var added = 0;
        var skipped = 0;
        var skippedInternal = 0;
        var skippedEmpty = 0;
        for (var i = 0; i < SEED.length; i++) {
            var item = SEED[i];
            if (!item || !item.worktree) continue;
            if (isInternal(item.worktree)) { skippedInternal++; continue; }
            if (item.id && tombs.indexOf(item.id) >= 0) { skipped++; continue; }
            if (tombPaths.indexOf(item.worktree) >= 0) { skipped++; continue; }
            if (closedPaths.indexOf(item.worktree) >= 0) { skipped++; continue; }
            if (emptyPaths.indexOf(item.worktree) >= 0) { skippedEmpty++; continue; }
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
        if (PENDING) {
            // Только что добавленный проект — активный: его id и путь в оба
            // поля, которые используют разные версии интерфейса.
            for (var pi = 0; pi < current.length; pi++) {
                if (current[pi] && current[pi].worktree === PENDING) {
                    for (var ui2 = 0; ui2 < SEED.length; ui2++) {
                        if (SEED[ui2] && SEED[ui2].worktree === PENDING && SEED[ui2].id) {
                            state.lastProjectID['local'] = SEED[ui2].id;
                        }
                    }
                    break;
                }
            }
        }
        if (!state.lastProjectID['local'] && SEED[0].id) {
            state.lastProjectID['local'] = SEED[0].id;
        }
        // Бандлы до 2.2.x держат выбранный проект в `lastProject` (scope → путь),
        // 2.2.4 — в `lastProjectID` (scope → id). Пишем оба: лишнее поле схема
        // отбрасывает сама, а старый интерфейс без него не выбирает проект.
        if (!state.lastProject || typeof state.lastProject !== 'object') state.lastProject = {};
        if (PENDING) {
            state.lastProject['local'] = PENDING;
        }
        if (!state.lastProject['local'] && current.length) {
            state.lastProject['local'] = current[0].worktree;
        }
        // Активным не может быть проект, которого больше нет в списке
        // (например, если это был внутренний каталог, убранный выше).
        var lastPath = state.lastProject['local'];
        var lastOk = false;
        for (var lp = 0; lp < current.length; lp++) {
            if (current[lp] && current[lp].worktree === lastPath) { lastOk = true; break; }
        }
        if (!lastOk && current.length) state.lastProject['local'] = current[0].worktree;
        localStorage.setItem(KEY, JSON.stringify(state));
        localStorage.setItem(ADDED_KEY, JSON.stringify(addedIds));
        localStorage.setItem(TOMB_KEY, JSON.stringify(tombs));
        localStorage.setItem(KNOWN_KEY, JSON.stringify(used));
        var finalPaths = [];
        for (var fp = 0; fp < current.length; fp++) {
            if (current[fp] && current[fp].worktree) finalPaths.push(current[fp].worktree);
        }
        localStorage.setItem(PATH_TOMB_KEY, JSON.stringify(tombPaths));
        localStorage.setItem(PATH_KNOWN_KEY, JSON.stringify(finalPaths));

        if (window.OCMobile && window.OCMobile.log) {
            window.OCMobile.log('projects seed: +' + added + ', удалённых пропущено ' + skipped
                + ', служебных ' + skippedInternal + ', без сессий ' + skippedEmpty
                + ', всего ' + current.length);
        }
    } catch (e) {
        if (window.OCMobile && window.OCMobile.log) {
            window.OCMobile.log('projects seed failed: ' + e);
        }
    }
})();
