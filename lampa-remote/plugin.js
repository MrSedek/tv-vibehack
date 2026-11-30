/*
 * lampa-remote: reports what Lampa's built-in player is playing to a lampa-remote server and runs
 * the commands it sends back (pause, seek, next episode...). The server fills in its own address
 * below when it serves this file, so add the plugin in Lampa as http://<server>:8765/plugin.js.
 *
 * Written in ES5 on purpose: TV WebViews can be old.
 */
(function () {
    'use strict';

    if (window.lampa_remote_started) return;
    window.lampa_remote_started = true;

    var BASE = '__LAMPA_REMOTE_BASE__';
    var POLL_TIMEOUT_S = 25;
    var REPORT_EVERY_MS = 1000;
    var SCREEN_DELAY_MS = 400;   // let Lampa redraw before the screen is read
    var MAX_ITEMS = 50;
    var MAX_FOUND = 10;
    var FIND_TIMEOUT_MS = 4000;  // the server waits 5 s for any answer
    var MAX_TEXT = 80;
    var SETTINGS_EVERY_MS = 1000;
    // watch: Online Mod listed sources in 2.1 s on the stick; a similar-titles list and the list after it
    // share this wait. The server waits 30 s for watch's answer.
    var WATCH_LIST_MS = 20000;
    var NEXT_AT_PERCENT = 90;    // an episode watched this far is finished: play the next one
    var RESUME_BELOW_PERCENT = 90; // Lampa's player picks up a saved position only below this
    var RESUME_MIN_S = 10;       // Lampa resumes only a saved position longer than this
    var CARD_TIMEOUT_MS = 4000;  // fetching the full card; open_card answers within the server's 5 s
    var WATCH_POLL_MS = 200;
    var SHELF_RECHECK_MS = 2000; // a shelf watch (no answer id) re-checks the settings guard this long
    var FOCUS_WAIT_MS = 1000;    // Online Mod focuses an item right after it draws the list
    var MENU_WAIT_MS = 10000;    // after pressing, a voice or quality menu may still pop up this long
    var MAX_MENUS = 2;
    var MAX_ITEM_TEXT = 200;
    // Lampa's own question "Начать с 17:30?" / "Начать сначала" (player_timecode 'ask'): never answered here.
    var TIMECODE_MENU = /начать|сначала|продолж|start|beginning|resum|continu/i;
    // Tests shorten the list wait; nothing in Lampa sets this.
    if (window.lampa_remote_watch_list_ms > 0) WATCH_LIST_MS = window.lampa_remote_watch_list_ms;
    // "S1 / Серия 2" (Online Mod), "2 сезон 5 серия", "Сезон 3, Серия 7", "S01E05"
    var SEASON_PATTERNS = [/\bS(\d+)/i, /(\d+)\s*сезон/i, /сезон\s*(\d+)/i];
    var EPISODE_PATTERNS = [/S\d+\s*E(\d+)/i, /серия\s*(\d+)/i, /(\d+)\s*серия/i, /\bE(\d+)/i, /episode\s*(\d+)/i];

    var state = blank();
    var lastCard = null;
    var currentUrl = null;
    var lastReport = 0;
    var reportTimer = null;
    var pollFailures = 0;
    var everConnected = false;
    var settingsWasOpen = false;

    function blank() {
        return {
            active: false,      // the player is open
            playing: false,     // video is running (not paused)
            title: '',          // what the player shows, e.g. "Серия 3"
            display: '',        // card title + episode, ready to show
            settings: settingsWasOpen, // Lampa's settings screen is open, or the page has no focus
            card: null,         // {id, title, original_title, year, type, poster}
            season: null,       // parsed from the title, e.g. "S1 / Серия 2" -> 1
            episode: null,      // ... -> 2
            current: 0,         // seconds
            duration: 0,        // seconds
            episode_index: null,
            episodes: 0,
            debug: { events: {}, last: null } // which player events arrived since the player opened
        };
    }

    function seen(name) {
        state.debug.events[name] = (state.debug.events[name] || 0) + 1;
        state.debug.last = name;
    }

    function firstNumber(text, patterns) {
        for (var i = 0; i < patterns.length; i++) {
            var m = patterns[i].exec(text);
            if (m) return parseInt(m[1], 10);
        }
        return null;
    }

    function setTitle(title) {
        state.title = title || '';
        state.season = firstNumber(state.title, SEASON_PATTERNS);
        state.episode = firstNumber(state.title, EPISODE_PATTERNS);
        updateDisplay();
    }

    // Where the current item sits in a playlist: trust Lampa's position, else match url, else title.
    // Online Mod gives playlist items lazy url functions, so the title match matters.
    function locate(list, position) {
        if (!list || !list.length) return null;
        if (typeof position === 'number' && position >= 0 && position < list.length) return position;
        var i = indexOfUrl(list, currentUrl);
        if (i !== null) return i;
        for (i = 0; i < list.length; i++) if (list[i] && state.title && list[i].title === state.title) return i;
        return null;
    }

    function num(x) {
        var n = parseFloat(x);
        return isFinite(n) ? n : 0;
    }

    function cardInfo(movie) {
        if (!movie) return null;
        var date = movie.release_date || movie.first_air_date || '';
        var isTv = !!(movie.first_air_date || movie.number_of_seasons || (movie.name && !movie.title));
        return {
            id: movie.id || null,
            title: movie.title || movie.name || '',
            original_title: movie.original_title || movie.original_name || '',
            year: date ? (parseInt(String(date).slice(0, 4), 10) || null) : null,
            type: isTv ? 'tv' : 'movie',
            poster: posterUrl(movie)
        };
    }

    // The poster as Lampa builds its own image URLs (TMDB.image adds the host and the user's proxy).
    function posterUrl(movie) {
        var path = movie && movie.poster_path;
        if (!path) return null;
        try {
            if (Lampa.TMDB && typeof Lampa.TMDB.image === 'function') return Lampa.TMDB.image('t/p/w300' + path);
        } catch (e) { /* fall back to the plain URL */ }
        return 'https://image.tmdb.org/t/p/w300' + path;
    }

    function updateDisplay() {
        var name = state.card && state.card.title;
        var t = state.title;
        state.display = name && t && t !== name ? name + ' — ' + t : (name || t || '');
    }

    function indexOfUrl(list, url) {
        if (!list || typeof url !== 'string' || !url) return null;
        for (var i = 0; i < list.length; i++) if (list[i] && list[i].url === url) return i;
        return null;
    }

    function request(method, path, body, timeoutMs, done) {
        var xhr = new XMLHttpRequest();
        xhr.open(method, BASE + path, true);
        xhr.timeout = timeoutMs;
        // text/plain keeps this a "simple" CORS request: no preflight from the TV's WebView.
        if (body !== null) xhr.setRequestHeader('Content-Type', 'text/plain;charset=UTF-8');
        xhr.onload = function () {
            if (done) done(xhr.status >= 200 && xhr.status < 300 ? xhr.responseText : null);
        };
        xhr.onerror = xhr.ontimeout = function () {
            if (done) done(null);
        };
        xhr.send(body);
    }

    // At most one report per REPORT_EVERY_MS unless forced (state changes are always sent at once).
    function report(force) {
        var now = Date.now();
        if (!force && now - lastReport < REPORT_EVERY_MS) {
            if (!reportTimer) {
                reportTimer = setTimeout(function () {
                    reportTimer = null;
                    report(true);
                }, REPORT_EVERY_MS - (now - lastReport));
            }
            return;
        }
        if (reportTimer) {
            clearTimeout(reportTimer);
            reportTimer = null;
        }
        lastReport = now;
        request('POST', '/state', JSON.stringify(state), 5000, null);
    }

    // Lampa's settings screen takes the controller; its name is a guess until checked on a TV.
    // A page without focus counts too: long Back opens the native menu of Lampa's Android shell
    // (change Lampa's address, backup and restore...) over the page, and the page loses focus.
    function settingsOpen() {
        return lampaSettingsOpen() || pageUnfocused();
    }

    function lampaSettingsOpen() {
        try {
            var c = Lampa.Controller && Lampa.Controller.enabled && Lampa.Controller.enabled();
            return !!(c && /settings/i.test(c.name || ''));
        } catch (e) {
            return false;
        }
    }

    // Only when the page can tell: without document.hasFocus nothing changes. A hidden page (Lampa in the
    // background) has no focus either, and that is not settings; without visibilityState it counts as visible.
    function pageUnfocused() {
        try {
            return typeof document !== 'undefined' && !!document && typeof document.hasFocus === 'function'
                && document.hasFocus() === false && document.visibilityState !== 'hidden';
        } catch (e) {
            return false;
        }
    }

    function watchSettings() {
        var open = settingsOpen();
        if (open !== settingsWasOpen) {
            settingsWasOpen = open;
            state.settings = open;
            report(true);
        }
        setTimeout(watchSettings, SETTINGS_EVERY_MS);
    }

    // Selectable elements on screen, in document order: on the screen, not hidden.
    function visibleItems() {
        var nodes = document.querySelectorAll('.selector');
        var items = [];
        for (var i = 0; i < nodes.length && items.length < MAX_ITEMS; i++) {
            var r = nodes[i].getBoundingClientRect();
            if (!(r.width > 0 && r.height > 0)) continue;
            if (r.right <= 0 || r.bottom <= 0 || r.left >= window.innerWidth || r.top >= window.innerHeight) continue;
            var text = String(nodes[i].textContent || '').replace(/\s+/g, ' ').replace(/^ | $/g, '').slice(0, MAX_TEXT);
            items.push({ el: nodes[i], text: text, focused: !!nodes[i].classList.contains('focus') });
        }
        return items;
    }

    function readScreen() {
        var activity = null, title = '', controller = null, focused = null;
        try {
            var a = Lampa.Activity && Lampa.Activity.active && Lampa.Activity.active();
            if (a) {
                activity = a.component || null;
                title = String(a.title || '');
            }
        } catch (e) { /* the screen is still worth reporting */ }
        try {
            var c = Lampa.Controller && Lampa.Controller.enabled && Lampa.Controller.enabled();
            controller = (c && c.name) || null;
        } catch (e) { /* ditto */ }
        var items = [];
        var found = document ? visibleItems() : [];
        for (var i = 0; i < found.length; i++) {
            items.push({ i: i, text: found[i].text, focused: found[i].focused });
            if (found[i].focused && focused === null) focused = found[i].text;
        }
        return {
            activity: activity,
            title: title,
            controller: controller,
            settings: settingsOpen(),
            player: state.active,
            focused: focused,
            items: items
        };
    }

    // By index, or by text: an exact match ignoring case first, then the first item containing it.
    function findItem(c) {
        var items = visibleItems();
        if (typeof c.index === 'number') return items[c.index] ? items[c.index].el : null;
        var want = String(c.text || '').replace(/\s+/g, ' ').replace(/^ | $/g, '').toLowerCase();
        var i;
        for (i = 0; i < items.length; i++) if (items[i].text.toLowerCase() === want) return items[i].el;
        for (i = 0; i < items.length; i++) if (items[i].text.toLowerCase().indexOf(want) !== -1) return items[i].el;
        return null;
    }

    function press(el) {
        if (Lampa.Controller && Lampa.Controller.focus) Lampa.Controller.focus(el);
        var e = document.createEvent('Event');
        e.initEvent('hover:enter', true, true);
        el.dispatchEvent(e);
    }

    function answer(id, ok, error, data) {
        setTimeout(function () {
            var result = { id: id, ok: ok, screen: readScreen() };
            if (error) result.error = error;
            if (data !== undefined) result.data = data;
            request('POST', '/result', JSON.stringify(result), 5000, null);
        }, SCREEN_DELAY_MS);
    }

    // Section -> the Activity Lampa's own menu pushes for it (read from Lampa's source, to be checked on a TV).
    function tr(key, fallback) {
        try {
            var t = Lampa.Lang && Lampa.Lang.translate && Lampa.Lang.translate(key);
            if (t && t !== key) return String(t);
        } catch (e) { /* use the fallback */ }
        return fallback;
    }

    function sectionActivity(section) {
        var favorite = { book: ['title_book', 'Закладки'], like: ['title_like', 'Понравилось'], wath: ['title_wath', 'Позже'] };
        var types = { bookmarks: 'book', likes: 'like', later: 'wath' };
        if (section === 'history') {
            var h = Lampa.Favorite && typeof Lampa.Favorite.historyActivity === 'function' && Lampa.Favorite.historyActivity();
            return h || { url: '', title: tr('title_history', 'История'), component: 'favorite', type: 'history' };
        }
        if (types[section]) {
            var f = favorite[types[section]];
            return { url: '', title: tr(f[0], f[1]), component: 'favorite', type: types[section] };
        }
        if (section === 'main') return { url: '', title: tr('menu_main', 'Главная'), component: 'main', source: 'tmdb' };
        if (section === 'movies') return { url: 'movie', title: tr('menu_movies', 'Фильмы'), component: 'category', source: 'tmdb' };
        if (section === 'series') return { url: 'tv', title: tr('menu_tv', 'Сериалы'), component: 'category', source: 'tmdb' };
        return null;
    }

    function mediaType(item, groupType) {
        if (item.media_type === 'movie' || item.media_type === 'tv') return item.media_type;
        if (groupType === 'movie' || groupType === 'tv') return groupType;
        return cardInfo(item).type;
    }

    // Candidates from whatever TMDB search answers with: a list of cards, {results}, or groups of those
    // (Lampa's own search returns one group per kind). Groups of another kind (people) are dropped, and
    // groups are taken round-robin so that movies cannot crowd the series out of the MAX_FOUND.
    function collectCandidates(res) {
        var buckets = [];
        function isKind(t) { return t === 'movie' || t === 'tv'; }
        function walk(node, groupType) {
            if (!node) return;
            if (node.length !== undefined && typeof node !== 'string') {
                var plain = [];
                for (var i = 0; i < node.length; i++) {
                    if (node[i] && node[i].results) walk(node[i], groupType);
                    else plain.push(node[i]);
                }
                if (plain.length) buckets.push({ type: groupType, items: plain });
            } else if (node.results) {
                var t = node.type || node.card_type || groupType;
                if (t && !isKind(t)) return;
                walk(node.results, t);
            }
        }
        walk(res, null);
        var out = [];
        for (var round = 0; out.length < MAX_FOUND; round++) {
            var any = false;
            for (var k = 0; k < buckets.length && out.length < MAX_FOUND; k++) {
                var item = buckets[k].items[round];
                if (item === undefined) continue;
                any = true;
                if (!item || !item.id) continue;
                if (item.media_type && !isKind(item.media_type)) continue;
                var info = cardInfo(item);
                out.push({ id: info.id, type: isKind(item.media_type) ? item.media_type : (isKind(buckets[k].type) ? buckets[k].type : info.type), title: info.title, original_title: info.original_title, year: info.year });
            }
            if (!any) break;
        }
        return out;
    }

    function getJson(url, done, fail) {
        if (Lampa.Reguest) {
            new Lampa.Reguest().silent(url, done, function (e) { fail(e); });
            return;
        }
        var xhr = new XMLHttpRequest();
        xhr.open('GET', url, true);
        xhr.timeout = FIND_TIMEOUT_MS;
        xhr.onload = function () {
            if (xhr.status < 200 || xhr.status >= 300) return fail('TMDB ' + xhr.status);
            try { done(JSON.parse(xhr.responseText)); } catch (e) { fail('bad TMDB answer'); }
        };
        xhr.onerror = xhr.ontimeout = function () { fail('TMDB unreachable'); };
        xhr.send(null);
    }

    // Lampa's own TMDB search: the source's search, else the raw search/multi, else Api.search.
    function tmdbSearch(query, done, fail) {
        var api = Lampa.Api;
        if (api && api.sources && api.sources.tmdb && typeof api.sources.tmdb.search === 'function') {
            return api.sources.tmdb.search({ query: query }, done, fail);
        }
        if (Lampa.TMDB && typeof Lampa.TMDB.api === 'function') {
            var url = Lampa.TMDB.api('search/multi?query=' + encodeURIComponent(query) + '&include_adult=false');
            if (url.indexOf('api_key=') === -1 && typeof Lampa.TMDB.key === 'function') url += '&api_key=' + Lampa.TMDB.key();
            return getJson(url, done, fail);
        }
        if (api && typeof api.search === 'function') return api.search({ query: query }, done, fail);
        fail('no TMDB search in this Lampa');
    }

    function runFind(c) {
        var finished = false;
        function finish(ok, error, data) {
            if (finished) return;
            finished = true;
            clearTimeout(timer);
            if (c.id) answer(c.id, ok, error, data);
        }
        var timer = setTimeout(function () { finish(false, 'search timed out'); }, FIND_TIMEOUT_MS);
        try {
            tmdbSearch(c.query, function (res) {
                var items;
                try { items = collectCandidates(res); } catch (e) { return finish(false, String((e && e.message) || e)); }
                finish(true, null, { items: items });
            }, function (e) {
                finish(false, String((e && e.message) || e || 'search failed'));
            });
        } catch (e) {
            finish(false, String((e && e.message) || e));
        }
    }

    function errorText(e, fallback) {
        return String((e && e.message) || e || fallback || 'failed');
    }

    function storageField(name) {
        try {
            var v = Lampa.Storage && typeof Lampa.Storage.field === 'function' ? Lampa.Storage.field(name) : null;
            return v === undefined || v === '' ? null : v;
        } catch (e) {
            return null;
        }
    }

    function controllerName() {
        try {
            var c = Lampa.Controller && Lampa.Controller.enabled && Lampa.Controller.enabled();
            return (c && c.name) || null;
        } catch (e) {
            return null;
        }
    }

    // Lampa's full card, as its card screen gets it: Online Mod keys saved positions by its fields, so
    // this one keeps "pick up where it stopped" working.
    function lampaFullCard(id, type, done, fail) {
        var api = Lampa.Api;
        var params = { id: id, method: type, source: 'tmdb', card: { id: id, source: 'tmdb' } };
        var got = function (data) { done(data && data.movie); };
        if (api && typeof api.full === 'function') return api.full(params, got, fail);
        var tmdb = api && api.sources && api.sources.tmdb;
        if (tmdb && typeof tmdb.full === 'function') return tmdb.full(params, got, fail);
        fail('no Api.full in this Lampa');
    }

    // The bare TMDB record through Lampa's own TMDB access (its key and proxy), in Lampa's language.
    function tmdbCard(id, type, done, fail) {
        if (!(Lampa.TMDB && typeof Lampa.TMDB.api === 'function')) return fail('no TMDB access in this Lampa');
        var url = Lampa.TMDB.api(type + '/' + id + '?language=' + encodeURIComponent(storageField('tmdb_lang') || 'ru'));
        if (url.indexOf('api_key=') === -1 && typeof Lampa.TMDB.key === 'function') url += '&api_key=' + Lampa.TMDB.key();
        getJson(url, function (json) {
            if (json && json.id && !json.source) json.source = 'tmdb';
            done(json);
        }, fail);
    }

    // The full card in at most CARD_TIMEOUT_MS: Lampa's, else the TMDB record. An attempt that has not
    // answered in its share of the time is passed over, but a card it brings later still counts.
    function fullCard(id, type, done, fail) {
        var attempts = [lampaFullCard, tmdbCard];
        var finished = false;
        var current = -1;
        var lastError = 'no card ' + id;
        var stepTimer = null;
        var timer = setTimeout(function () { end(null, 'card timed out'); }, CARD_TIMEOUT_MS);
        function end(card, error) {
            if (finished) return;
            finished = true;
            clearTimeout(timer);
            clearTimeout(stepTimer);
            if (card) done(card);
            else fail(error);
        }
        function next(from, error) {
            if (finished || from !== current) return;
            if (error) lastError = error;
            clearTimeout(stepTimer);
            var i = ++current;
            if (i >= attempts.length) return end(null, lastError);
            stepTimer = setTimeout(function () { next(i, 'card timed out'); }, CARD_TIMEOUT_MS / attempts.length);
            try {
                attempts[i](id, type, function (card) {
                    if (card && card.id) end(card);
                    else next(i, 'no card ' + id);
                }, function (e) {
                    next(i, errorText(e));
                });
            } catch (e) {
                next(i, errorText(e));
            }
        }
        next(-1, null);
    }

    // Lampa's card screen hangs on a spinner with a bare {id, source} card (seen on the stick): push the
    // whole card, as Lampa's own lists do.
    function openCard(c) {
        fullCard(c.card, c.type, function (card) {
            var error = null;
            try {
                Lampa.Activity.push({ url: '', component: 'full', id: card.id, method: c.type, card: card, source: 'tmdb' });
            } catch (e) {
                error = errorText(e);
            }
            if (c.id) answer(c.id, !error, error);
        }, function (error) {
            if (c.id) answer(c.id, false, error);
        });
    }

    // A TV card from TMDB has `name`/`original_name`/`first_air_date` only; Online Mod searches by
    // `title` and keys positions by `original_title`, so fill those in (on a copy).
    function normalizeCard(card) {
        var out = {};
        for (var k in card) if (Object.prototype.hasOwnProperty.call(card, k)) out[k] = card[k];
        if (!out.title && out.name) out.title = out.name;
        if (!out.original_title && out.original_name) out.original_title = out.original_name;
        if (!out.release_date && out.first_air_date) out.release_date = out.first_air_date;
        return out;
    }

    function hasOnlineMod() {
        try {
            return !!(Lampa.Component && typeof Lampa.Component.get === 'function' && Lampa.Component.get('online_mod'));
        } catch (e) {
            return false;
        }
    }

    // The activity Online Mod's own button pushes (online_mod 25.10.2026).
    function onlineModActivity(card) {
        return {
            url: '', title: tr('online_mod_title_full', 'Онлайн Мод'), component: 'online_mod',
            search: card.title, search_one: card.title, search_two: card.original_title, movie: card, page: 1
        };
    }

    function itemText(el) {
        return String(el.textContent || '').replace(/\s+/g, ' ').replace(/^ | $/g, '');
    }

    // Online Mod's list (episodes, voices or similar titles) on its own screen: `.selector.online`, which
    // leaves out its header (search, balancer, filter) and lists on screens behind it.
    function onlineItems() {
        var root = document;
        try {
            var a = Lampa.Activity && Lampa.Activity.active && Lampa.Activity.active();
            if (a && a.component !== 'online_mod') return [];
            var r = a && a.activity && a.activity.render && a.activity.render();
            if (r && (r[0] || r).querySelectorAll) root = r[0] || r;
        } catch (e) { /* the whole document then */ }
        var nodes = root.querySelectorAll('.selector.online');
        var items = [];
        for (var i = 0; i < nodes.length; i++) {
            var rect = nodes[i].getBoundingClientRect();
            if (rect.width > 0 && rect.height > 0) items.push(nodes[i]);
        }
        return items;
    }

    function focusedIndex(items) {
        for (var i = 0; i < items.length; i++) if (items[i].classList.contains('focus')) return i;
        return -1;
    }

    // Online Mod's own choice, should its focus not show: a series' last watched item, else the first.
    function onlineModChoice(items, isTv) {
        if (isTv) {
            for (var i = items.length - 1; i >= 0; i--) {
                if (items[i].querySelector && items[i].querySelector('.torrent-item__viewed')) return i;
            }
        }
        return 0;
    }

    // Waits for Online Mod's list until `deadline`, then done(items, focused index), or done(null).
    // `stale`: an item pressed before; the list is new once that item is gone.
    function waitList(deadline, stale, done) {
        var seenAt = null;
        (function tick() {
            var items = [];
            try { items = onlineItems(); } catch (e) { /* not there yet */ }
            if (stale && items.indexOf(stale) !== -1) items = [];
            var focused = focusedIndex(items);
            if (items.length) {
                if (seenAt === null) seenAt = Date.now();
                if (focused >= 0 || Date.now() - seenAt >= FOCUS_WAIT_MS) return done(items, focused);
            }
            if (Date.now() >= deadline) return items.length ? done(items, focused) : done(null, -1);
            setTimeout(tick, WATCH_POLL_MS);
        })();
    }

    // Episodes and voices carry Lampa's timeline text, "… / Просмотрено - 17 м. из 43 м. / 41%";
    // Online Mod's similar titles ("Интерстеллар 2014 / Interstellar") carry none.
    function hasProgress(text) {
        return /просмотрено\s*-/i.test(text) || /\/\s*\d{1,3}\s*%$/.test(text);
    }

    function isSimilars(items) {
        for (var i = 0; i < items.length; i++) if (hasProgress(itemText(items[i]))) return false;
        return true;
    }

    function normTitle(s) {
        return String(s || '').toLowerCase().replace(/ё/g, 'е')
            .replace(/[\u2000-\u206f\u2e00-\u2e7f\u3000-\u303f]|[^\s\w\u00c0-\uffff]|_/g, ' ')
            .replace(/\s+/g, ' ').replace(/^ | $/g, '');
    }

    // A similar title's names and year: names are split on "/" and one of them carries the year, as in
    // "Интерстеллар 2014 / Interstellar" or HDrezka's "Пусть послужит вам уроком / Истинное образование
    // 2026 / Chamgyoyuk / Teach You a Lesson". Each name counts with and without a trailing year, so
    // titles ending in a number ("Бегущий по лезвию 2049 2017") still compare; " / "-separated names are
    // kept whole as well, for titles with a slash of their own ("Fate/Zero").
    function similarParse(text) {
        var raw = [];
        var segments = text.split(/\s+\/\s+/);
        var i, j;
        for (i = 0; i < segments.length; i++) {
            raw.push(segments[i]);
            var pieces = segments[i].split('/');
            if (pieces.length > 1) for (j = 0; j < pieces.length; j++) raw.push(pieces[j]);
        }
        var names = [];
        var years = [];
        for (i = 0; i < raw.length; i++) {
            var name = raw[i].replace(/^\s+|\s+$/g, '');
            var m = /^(.*?)[\s,(]*((?:19|20)\d{2})\)?$/.exec(name);
            if (m) {
                years.push(parseInt(m[2], 10));
                names.push(normTitle(m[1]));
            }
            names.push(normTitle(name));
        }
        if (!years.length) {
            // no name ends in a year: take one anywhere in the text, off the name it sits in
            var any = /(?:^|\D)((?:19|20)\d{2})(?!\d)/.exec(text);
            if (any) {
                years.push(parseInt(any[1], 10));
                for (i = 0; i < raw.length; i++) if (raw[i].indexOf(any[1]) !== -1) names.push(normTitle(raw[i].replace(any[1], ' ')));
            }
        }
        return { names: names, years: years };
    }

    // The year agrees (when both are known), and any of the similar's names is the card's title or
    // original title.
    function similarMatches(text, info) {
        var parsed = similarParse(text);
        var i;
        if (info.year && parsed.years.length) {
            var sameYear = false;
            for (i = 0; i < parsed.years.length; i++) if (parsed.years[i] === info.year) sameYear = true;
            if (!sameYear) return false;
        }
        var card = [normTitle(info.title), normTitle(info.original_title)];
        for (i = 0; i < parsed.names.length; i++) {
            var name = parsed.names[i];
            if (name && (name === card[0] || name === card[1])) return true;
        }
        return false;
    }

    // "Просмотрено - 2 ч. 49 м. из …" -> seconds
    function seenSeconds(text) {
        var m = /просмотрено\s*-\s*(.*?)\s+из\s/i.exec(text);
        if (!m) return null;
        var units = { 'ч': 3600, 'м': 60, 'с': 1 };
        var re = /(\d+)\s*([чмс])/gi;
        var total = 0, u;
        while ((u = re.exec(m[1]))) total += parseInt(u[1], 10) * units[u[2].toLowerCase()];
        return total || null;
    }

    // Lampa's saved position for an item, keyed as Online Mod keys it.
    function timelineOf(card, isTv, text) {
        try {
            if (!(Lampa.Timeline && typeof Lampa.Timeline.view === 'function' && Lampa.Utils && typeof Lampa.Utils.hash === 'function')) return null;
            var season = isTv ? firstNumber(text, SEASON_PATTERNS) : null;
            var episode = isTv ? firstNumber(text, EPISODE_PATTERNS) : null;
            if (isTv && !(season && episode)) return null;
            return Lampa.Timeline.view(Lampa.Utils.hash(season
                ? [season, season > 10 ? ':' : '', episode, card.original_title].join('')
                : card.original_title)) || null;
        } catch (e) {
            return null;
        }
    }

    // How far an item was watched: Lampa's timeline (a float percent and the exact second) when it knows
    // the item, else what Online Mod prints in the item. The printed percent is rounded ("0%" for 46 s of
    // 2 h 49 m), so it never decides alone when the timeline is there.
    function progressOf(el, card, isTv) {
        var text = itemText(el);
        var line = timelineOf(card, isTv, text);
        var known = !!line && (num(line.percent) > 0 || num(line.time) > 0);
        var m = /\/\s*(\d{1,3})\s*%$/.exec(text);
        var percent = known ? num(line.percent) : (m ? parseInt(m[1], 10) : 0);
        var time = known && num(line.time) > 0 ? num(line.time) : seenSeconds(text);
        return { text: text, percent: percent, time: time };
    }

    function menuItems() {
        var nodes = document.querySelectorAll('.selectbox-item');
        var items = [];
        for (var i = 0; i < nodes.length; i++) {
            var r = nodes[i].getBoundingClientRect();
            if (r.width > 0 && r.height > 0) items.push(nodes[i]);
        }
        return items;
    }

    function activeActivity() {
        try {
            return (Lampa.Activity && Lampa.Activity.active && Lampa.Activity.active()) || null;
        } catch (e) {
            return null;
        }
    }

    // After the press Online Mod may ask for a voice or a quality first: take the first item. Only on the
    // Online Mod screen `screen` where `pressed` was pressed, and only until the owner takes over: a key
    // press, another screen, or the focus leaving the pressed item before any menu (Online Mod's
    // "Балансер" header is a Select too, and so is the card's "Смотреть"). Lampa's own "start from …?"
    // question is left alone, it goes on by itself. Stops once the player is up.
    function takeMenus(pressed, screen) {
        var until = Date.now() + MENU_WAIT_MS;
        var taken = 0;
        var last = null;
        var keyed = false;
        var keys = typeof window.addEventListener === 'function';
        function onKey() { keyed = true; }
        function stop() {
            if (keys) window.removeEventListener('keydown', onKey, true);
        }
        if (!(screen && screen.component === 'online_mod')) return;
        if (keys) window.addEventListener('keydown', onKey, true);
        (function tick() {
            if (keyed || state.active || taken >= MAX_MENUS || Date.now() >= until || activeActivity() !== screen) return stop();
            try {
                if (controllerName() === 'select') {
                    var menu = menuItems();
                    if (menu.length && menu[0] !== last) {
                        var title = document.querySelector && document.querySelector('.selectbox__title');
                        var words = title ? itemText(title) : '';
                        for (var i = 0; i < menu.length; i++) words += ' ' + itemText(menu[i]);
                        if (TIMECODE_MENU.test(words)) return stop();
                        last = menu[0];
                        taken++;
                        press(last);
                    }
                } else if (!taken && !pressed.classList.contains('focus')) {
                    return stop();
                }
            } catch (e) {
                return stop();
            }
            setTimeout(tick, WATCH_POLL_MS);
        })();
    }

    // Plays a title through Online Mod: its activity with the full card, then the item it focused (for a
    // series the next one when that is finished); Lampa's player picks up the saved position itself.
    // Without an answer id (the bridge's shelf) errors reach nobody: without Online Mod the card opens.
    function runWatch(c) {
        var finished = false;
        function finish(ok, error, data) {
            if (finished) return;
            finished = true;
            if (c.id) answer(c.id, ok, error, data);
        }
        if (!hasOnlineMod()) {
            if (c.id) return finish(false, 'no_online_mod');
            return openCard(c);
        }
        var isTv = c.type === 'tv';
        fullCard(c.card, c.type, function (fetched) {
            var card = normalizeCard(fetched);
            var info = cardInfo(card);
            var deadline;
            function onList(items, focused, afterSimilar) {
                if (!items) return finish(false, 'no_sources');
                if (settingsOpen()) return finish(false, 'settings');
                var i;
                if (isSimilars(items)) {
                    // exactly one may be this card, never the first of several blindly; a lone similar is
                    // pressed as it is: Online Mod already searched for this card
                    var matches = [];
                    for (i = 0; i < items.length; i++) if (similarMatches(itemText(items[i]), info)) matches.push(items[i]);
                    var similar = matches.length === 1 ? matches[0] : (items.length === 1 ? items[0] : null);
                    if (afterSimilar || !similar) return finish(false, 'ambiguous_source');
                    press(similar);
                    return waitList(deadline, similar, function (more, f) {
                        try {
                            onList(more, f, true);
                        } catch (e) {
                            finish(false, errorText(e));
                        }
                    });
                }
                i = focused >= 0 ? focused : onlineModChoice(items, isTv);
                var p = progressOf(items[i], card, isTv);
                if (isTv && p.percent >= NEXT_AT_PERCENT) {
                    if (++i >= items.length) return finish(false, 'season_done');
                    p = progressOf(items[i], card, isTv);
                }
                var timecode = storageField('player_timecode');
                var resume = p.time > RESUME_MIN_S && p.percent < RESUME_BELOW_PERCENT && timecode !== 'again';
                // the list is only counted while Online Mod's screen is active: this is the screen we pushed
                var screen = activeActivity();
                press(items[i]);
                finish(true, null, { title: info.title, item: p.text.slice(0, MAX_ITEM_TEXT), resume_s: resume ? Math.round(p.time) : null, timecode: timecode });
                takeMenus(items[i], screen);
            }
            try {
                // "включи X": what plays now stops, or the item would be pressed behind the running player
                if (state.active) Lampa.Player.close();
                // Lampa's own card screen is never opened: the player's start takes the card from here
                lastCard = card;
                Lampa.Activity.push(onlineModActivity(card));
                deadline = Date.now() + WATCH_LIST_MS;
                waitList(deadline, null, function (items, focused) {
                    try {
                        onList(items, focused, false);
                    } catch (e) {
                        finish(false, errorText(e));
                    }
                });
            } catch (e) {
                finish(false, errorText(e));
            }
        }, function (error) {
            finish(false, error);
        });
    }

    // A shelf watch has no answer id, so nobody hears a refusal: the bridge's translucent trampoline may
    // sit over Lampa for a moment (focus gone), so look again for a while before giving up silently.
    function retryShelfWatch(c) {
        var until = Date.now() + SHELF_RECHECK_MS;
        (function tick() {
            if (!settingsOpen()) return runUi(c);
            if (Date.now() < until) setTimeout(tick, WATCH_POLL_MS);
        })();
    }

    function runUi(c) {
        var error = null;
        try {
            if (settingsOpen() && (c.cmd === 'select' || c.cmd === 'open' || c.cmd === 'watch' || (c.cmd === 'nav' && c.dir !== 'back'))) {
                if (c.cmd === 'watch' && !c.id && !c.rechecked) {
                    c.rechecked = true;
                    return retryShelfWatch(c);
                }
                error = 'settings'; // moving around in the settings could change them
            } else if (c.cmd === 'find') {
                return runFind(c);
            } else if (c.cmd === 'watch') {
                return runWatch(c);
            } else if (c.cmd === 'open_card') {
                return openCard(c);
            } else {
                switch (c.cmd) {
                    case 'open':
                        var activity = sectionActivity(c.section);
                        if (activity) Lampa.Activity.push(activity);
                        else error = 'bad section';
                        break;
                    case 'search': Lampa.Search.open({ input: c.query }); break;
                    case 'nav':
                        if (c.dir === 'enter') Lampa.Controller.enter();
                        else if (c.dir === 'back') Lampa.Controller.back();
                        else Lampa.Controller.move(c.dir);
                        break;
                    case 'select':
                        var el = findItem(c);
                        if (el) press(el);
                        else error = 'not found';
                        break;
                }
            }
        } catch (e) {
            error = String((e && e.message) || e);
        }
        if (c.id) answer(c.id, !error, error);
    }

    var UI_COMMANDS = { search: 1, open_card: 1, nav: 1, select: 1, screen: 1, find: 1, open: 1, watch: 1 };

    function exec(c) {
        if (c && UI_COMMANDS[c.cmd] === 1) return runUi(c);
        if (!c || !state.active) return; // nothing to control while the player is closed
        var video = Lampa.PlayerVideo;
        try {
            switch (c.cmd) {
                case 'play': video.play(); break;
                case 'pause': video.pause(); break;
                case 'playpause': video.playpause(); break;
                case 'seek': video.to(num(c.value)); break;
                case 'rewind': video.rewind(num(c.value) > 0, Math.abs(num(c.value))); break;
                case 'next': Lampa.PlayerPlaylist.next(); break;
                case 'prev': Lampa.PlayerPlaylist.prev(); break;
                case 'close': Lampa.Player.close(); break;
            }
        } catch (e) {
            if (window.console) console.log('lampa-remote', 'command failed', c, e);
        }
    }

    function notify(text) {
        try {
            if (Lampa.Noty) Lampa.Noty.show(text);
        } catch (e) { /* cosmetic only */ }
    }

    function poll() {
        // The first poll after start or after a lost connection returns at once, so the server
        // learns the state (and the user sees the notice) without waiting a full long poll.
        var wait = everConnected && !pollFailures ? POLL_TIMEOUT_S : 0;
        request('GET', '/poll?timeout=' + wait, null, (wait + 10) * 1000, function (text) {
            if (text === null) {
                pollFailures++;
                setTimeout(poll, Math.min(30000, 2000 * pollFailures));
                return;
            }
            if (pollFailures || !everConnected) report(true); // (re)connected: the server may have restarted
            if (!everConnected) notify('lampa-remote: пульт подключён');
            everConnected = true;
            pollFailures = 0;
            var commands = [];
            try {
                commands = JSON.parse(text).commands || [];
            } catch (e) { /* ignore a bad reply, keep polling */ }
            for (var i = 0; i < commands.length; i++) exec(commands[i]);
            poll();
        });
    }

    function start() {
        Lampa.Listener.follow('full', function (e) {
            if (e && e.type === 'complite' && e.data && e.data.movie) lastCard = e.data.movie;
        });

        Lampa.Player.listener.follow('start', function (data) {
            data = data || {};
            state = blank();
            seen('start');
            state.active = true;
            currentUrl = data.url;
            state.card = cardInfo(data.card || data.movie || lastCard);
            setTitle(data.title);
            if (data.playlist && data.playlist.length) {
                state.episodes = data.playlist.length;
                state.episode_index = locate(data.playlist, null);
            }
            report(true);
        });

        Lampa.Player.listener.follow('destroy', function () {
            state = blank();
            currentUrl = null;
            report(true);
        });

        Lampa.PlayerVideo.listener.follow('timeupdate', function (e) {
            if (!state.active || !e) return;
            seen('timeupdate');
            state.current = num(e.current);
            state.duration = num(e.duration);
            report(false);
        });

        Lampa.PlayerVideo.listener.follow('play', function () {
            if (!state.active) return;
            seen('play');
            state.playing = true;
            report(true);
        });

        Lampa.PlayerVideo.listener.follow('pause', function () {
            if (!state.active) return;
            seen('pause');
            state.playing = false;
            report(true);
        });

        Lampa.PlayerVideo.listener.follow('ended', function () {
            if (!state.active) return;
            seen('ended');
            state.playing = false;
            report(true);
        });

        if (Lampa.PlayerPlaylist && Lampa.PlayerPlaylist.listener) {
            // Online Mod hands the season's playlist over after the player has started.
            Lampa.PlayerPlaylist.listener.follow('set', function (e) {
                if (!state.active || !e || !e.playlist) return;
                seen('playlist_set');
                state.episodes = e.playlist.length;
                state.episode_index = locate(e.playlist, e.position);
                report(true);
            });

            // Next/previous episode inside the player does not fire Player 'start' again.
            Lampa.PlayerPlaylist.listener.follow('select', function (e) {
                if (!state.active || !e || !e.item) return;
                seen('playlist_select');
                currentUrl = e.item.url;
                setTitle(e.item.title || state.title);
                if (e.playlist && e.playlist.length) {
                    state.episodes = e.playlist.length;
                    state.episode_index = locate(e.playlist, e.position);
                } else if (typeof e.position === 'number') {
                    state.episode_index = e.position;
                }
                state.current = 0;
                state.duration = 0;
                report(true);
            });
        }

        poll();
        setTimeout(watchSettings, SETTINGS_EVERY_MS);
    }

    if (window.appready) start();
    else Lampa.Listener.follow('app', function (e) {
        if (e && e.type === 'ready') start();
    });
})();
