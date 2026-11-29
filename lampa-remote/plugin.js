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
    var MAX_TEXT = 80;
    var SETTINGS_EVERY_MS = 1000;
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

    function answer(id, ok, error) {
        setTimeout(function () {
            var result = { id: id, ok: ok, screen: readScreen() };
            if (error) result.error = error;
            request('POST', '/result', JSON.stringify(result), 5000, null);
        }, SCREEN_DELAY_MS);
    }

    function runUi(c) {
        var error = null;
        try {
            if (settingsOpen() && (c.cmd === 'select' || (c.cmd === 'nav' && c.dir !== 'back'))) {
                error = 'settings'; // moving around in the settings could change them
            } else {
                switch (c.cmd) {
                    case 'search': Lampa.Search.open({ input: c.query }); break;
                    case 'open_card':
                        Lampa.Activity.push({
                            url: '', component: 'full', id: c.card, method: c.type, source: 'tmdb',
                            card: { id: c.card, source: 'tmdb' }
                        });
                        break;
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

    var UI_COMMANDS = { search: 1, open_card: 1, nav: 1, select: 1, screen: 1 };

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
