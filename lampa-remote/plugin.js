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

    var state = blank();
    var lastCard = null;
    var lastReport = 0;
    var reportTimer = null;
    var pollFailures = 0;
    var everConnected = false;

    function blank() {
        return {
            active: false,      // the player is open
            playing: false,     // video is running (not paused)
            title: '',          // what the player shows, e.g. "Серия 3"
            display: '',        // card title + episode, ready to show
            card: null,         // {id, title, original_title, year, type}
            current: 0,         // seconds
            duration: 0,        // seconds
            episode_index: null,
            episodes: 0
        };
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
            type: isTv ? 'tv' : 'movie'
        };
    }

    function updateDisplay() {
        var name = state.card && state.card.title;
        var t = state.title;
        state.display = name && t && t !== name ? name + ' — ' + t : (name || t || '');
    }

    function indexOfUrl(list, url) {
        if (!list || !url) return null;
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

    function exec(c) {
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
            state.active = true;
            state.title = data.title || '';
            state.card = cardInfo(data.card || data.movie || lastCard);
            if (data.playlist && data.playlist.length) {
                state.episodes = data.playlist.length;
                state.episode_index = indexOfUrl(data.playlist, data.url);
            }
            updateDisplay();
            report(true);
        });

        Lampa.Player.listener.follow('destroy', function () {
            state = blank();
            report(true);
        });

        Lampa.PlayerVideo.listener.follow('timeupdate', function (e) {
            if (!state.active || !e) return;
            state.current = num(e.current);
            state.duration = num(e.duration);
            report(false);
        });

        Lampa.PlayerVideo.listener.follow('play', function () {
            if (!state.active) return;
            state.playing = true;
            report(true);
        });

        Lampa.PlayerVideo.listener.follow('pause', function () {
            if (!state.active) return;
            state.playing = false;
            report(true);
        });

        Lampa.PlayerVideo.listener.follow('ended', function () {
            if (!state.active) return;
            state.playing = false;
            report(true);
        });

        // Next/previous episode inside the player does not fire Player 'start' again.
        if (Lampa.PlayerPlaylist && Lampa.PlayerPlaylist.listener) {
            Lampa.PlayerPlaylist.listener.follow('select', function (e) {
                if (!state.active || !e || !e.item) return;
                state.title = e.item.title || state.title;
                if (typeof e.position === 'number') state.episode_index = e.position;
                if (e.playlist && e.playlist.length) state.episodes = e.playlist.length;
                state.current = 0;
                state.duration = 0;
                updateDisplay();
                report(true);
            });
        }

        poll();
    }

    if (window.appready) start();
    else Lampa.Listener.follow('app', function (e) {
        if (e && e.type === 'ready') start();
    });
})();
