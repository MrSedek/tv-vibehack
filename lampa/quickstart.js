/*
 * Быстрый запуск для Lampa.
 *
 * Слой поверх уже установленных онлайн-плагинов: открывает экран плагина, находит в списке нужную
 * серию или вариант фильма и запускает. О сайтах и ссылках на видео ничего не знает.
 * При любом сомнении оставляет на экране обычный список.
 *
 * ES5 без сборки: телевизоры приходят со старыми WebView.
 */
(function () {
    'use strict';

    var WATCHED = 90; // с какого процента серия считается просмотренной, как в самой Lampa

    /* ---------- Логика без DOM, проверяется в test/core.test.js ---------- */

    var core = {
        isSerial: function (movie) {
            return Boolean(movie.name || movie.original_name || movie.number_of_seasons);
        },

        // У фильма и сериала в TMDB бывает один и тот же id
        cardKey: function (movie) {
            return (core.isSerial(movie) ? 'tv_' : 'movie_') + movie.id;
        },

        // [[сезон, число серий]]. У карточки с постера сезонов нет, тогда берём сохранённые
        seasonsOf: function (movie, rec) {
            var list = (movie.seasons || []).filter(function (s) {
                return s.season_number > 0 && s.episode_count > 0;
            }).map(function (s) {
                return [s.season_number, s.episode_count];
            });

            return list.length ? list : (rec && rec.seasons) || [];
        },

        // Двоеточие с 11-го сезона, иначе 11x5 совпадёт с 1x15. Так же считают Lampa и online_mod
        fileHash: function (movie, season, episode, hash) {
            var title = movie.original_title || movie.original_name;

            return core.isSerial(movie) ? hash([season, season > 10 ? ':' : '', episode, title].join('')) : hash(title);
        },

        // Источник может нумеровать серии не так, как TMDB, поэтому ищем с запасом
        findEpisode: function (movie, seasons, wanted, hash) {
            var counts = {}, last = 30, s, e, max;

            seasons.forEach(function (item) {
                counts[item[0]] = item[1];
                last = Math.max(last, item[0] + 5);
            });

            for (s = 1; s <= last; s++) {
                max = Math.max(100, (counts[s] || 0) + 50);

                for (e = 1; e <= max; e++) {
                    if (core.fileHash(movie, s, e, hash) === wanted) return { season: s, episode: e };
                }
            }

            return null;
        },

        // Какую серию включать. null: продолжать нечего, пусть выберет человек
        target: function (movie, rec, view, now) {
            if (!rec || !core.isSerial(movie) || !rec.season) return null;

            var seasons = core.seasonsOf(movie, rec);
            var last = { season: rec.season, episode: rec.episode, time: rec.at || 0 };

            seasons.forEach(function (item) {
                for (var e = 1; e <= item[1]; e++) {
                    var road = view(item[0], e);

                    if (road.percent && (road.updated || 0) > last.time) {
                        last = { season: item[0], episode: e, time: road.updated };
                    }
                }
            });

            if ((view(last.season, last.episode).percent || 0) < WATCHED) {
                return { season: last.season, episode: last.episode };
            }

            var next = core.next(seasons, last);

            return next && core.aired(movie, next, now) ? next : null;
        },

        next: function (seasons, last) {
            var count = 0, after = false;

            seasons.forEach(function (item) {
                if (item[0] === last.season) count = item[1];
                if (item[0] === last.season + 1) after = true;
            });

            if (last.episode !== count) return { season: last.season, episode: last.episode + 1 };

            return after ? { season: last.season + 1, episode: 1 } : null;
        },

        aired: function (movie, episode, now) {
            var soon = movie.next_episode_to_air;

            if (!soon || !soon.air_date) return true;

            var order = (episode.season - soon.season_number) || (episode.episode - soon.episode_number);

            return order < 0 || (order === 0 && Date.parse(soon.air_date) <= now);
        },

        // Состояние фильтра online_mod, сдвинутое на нужный сезон
        shiftChoice: function (choice, from, to) {
            var copy = {};

            for (var key in choice) {
                if (key !== 'source') copy[key] = choice[key];
            }

            if (from !== to) {
                copy.season = Math.max(0, (copy.season || 0) + to - from);

                if ('season_id' in copy) {
                    copy.season_id = !copy.season_id || String(copy.season_id) === String(from) ? String(to) : '';
                }
            }

            return copy;
        },

        // «360p ~ 1080p / Озвучка / ещё что-то»
        voiceOf: function (text) {
            return (text.split(' / ')[1] || '').trim();
        },

        // Что делать со списком на экране. Для фильма в goal есть label, для серии нет
        decide: function (rows, goal) {
            if (!rows.length) return { action: 'wait' };

            var stop = function (reason) {
                return { action: 'stop', reason: reason };
            };
            var pick = function (test) {
                var found = [];

                rows.forEach(function (row, i) {
                    if (test(row)) found.push(i);
                });

                return found;
            };

            var files = pick(function (row) { return row.hash; });

            if (!files.length) {
                var same = goal.similar ? pick(function (row) { return row.label === goal.similar; }) : [];

                return same.length === 1 ? { action: 'similar', index: same[0] } : stop('similar');
            }

            var found = pick(function (row) { return row.hash === goal.hash; });

            if (!found.length) return stop('missing');

            if (typeof goal.label === 'string') {
                found = pick(function (row) { return row.hash === goal.hash && row.label === goal.label; });
            }
            else if (goal.voice) {
                found = pick(function (row) {
                    return row.hash === goal.hash && (!row.voice || row.voice === goal.voice);
                });
            }

            if (!found.length) return stop('voice');

            return found.length === 1 ? { action: 'play', index: found[0] } : stop('ambiguous');
        }
    };

    if (typeof module !== 'undefined' && module.exports) {
        module.exports = core;
        return;
    }

    if (window.lampa_quickstart) return;
    window.lampa_quickstart = true;

    /* ---------- Хранилище ---------- */

    var RECORDS = 'quickstart_records';
    var LAST_PLUGIN = 'quickstart_component';

    function records() {
        return Lampa.Storage.cache(RECORDS, 500, {});
    }

    function saveRecord(movie, rec) {
        var all = records(), key = core.cardKey(movie);

        delete all[key]; // свежие в конец: при переполнении Lampa выбрасывает первые
        all[key] = rec;

        Lampa.Storage.set(RECORDS, all);
        Lampa.Storage.set(LAST_PLUGIN, rec.component);
    }

    /* ---------- Состояние online_mod: балансер, сезон, озвучка ---------- */

    var onlineMod = {
        name: 'online_mod',

        savesPerCard: function () {
            return Lampa.Storage.field('online_mod_save_last_balanser') === true;
        },

        read: function (movie) {
            var last = this.savesPerCard() ? Lampa.Storage.cache('online_mod_last_balanser', 200, {}) : {};

            return {
                balanser: last[movie.id] || Lampa.Storage.get('online_mod_balanser', '') + '',
                choice: core.shiftChoice(Lampa.Storage.get('online_mod_filter', '{}'), 0, 0)
            };
        },

        write: function (movie, state, from, to) {
            if (!state || !state.balanser) return;

            var put = function (name, max, value) {
                var data = Lampa.Storage.cache(name, max, {});

                data[movie.id] = value;

                Lampa.Storage.set(name, data);
            };

            Lampa.Storage.set('online_mod_balanser', state.balanser);

            if (this.savesPerCard()) put('online_mod_last_balanser', 200, state.balanser);

            put('online_mod_choice_' + state.balanser, 500, core.shiftChoice(state.choice, from, to));
        }
    };

    /* ---------- Установленные онлайн-плагины и их экран ---------- */

    function plugins() {
        return Lampa.Manifest.plugins.filter(function (plugin) {
            return plugin.type === 'video' && plugin.component && plugin.onContextLauch;
        });
    }

    function pluginBy(component) {
        return plugins().filter(function (plugin) {
            return plugin.component === component;
        })[0];
    }

    // null: плагинов несколько, и какой нужен, ещё не знаем
    function choosePlugin(rec) {
        var all = plugins();

        return (rec && pluginBy(rec.component)) ||
            pluginBy(Lampa.Storage.get(LAST_PLUGIN, '') + '') ||
            (all.length === 1 ? all[0] : null);
    }

    function askPlugin(done) {
        var enabled = Lampa.Controller.enabled().name;

        Lampa.Select.show({
            title: tr('quickstart_source'),
            items: plugins().map(function (plugin) {
                return { title: plugin.name, subtitle: plugin.description, component: plugin.component };
            }),
            onSelect: function (item) {
                Lampa.Controller.toggle(enabled);
                Lampa.Storage.set(LAST_PLUGIN, item.component);

                done();
            },
            onBack: function () {
                Lampa.Controller.toggle(enabled);
            }
        });
    }

    // Активный экран, если это список онлайн-плагина
    function onlineScreen() {
        var active = Lampa.Activity.active();

        return active && active.activity && active.movie && active.movie.id && pluginBy(active.component) ? active : null;
    }

    function rowsOf(screen) {
        return screen.activity.render().find('.torrent-list .selector').not('.simple-button, .online-empty *');
    }

    function clean(text) {
        return text.replace(/\s+/g, ' ').trim();
    }

    function readRow(element) {
        var copy = $(element).clone();
        var hash = copy.find('.time-line').attr('data-hash') || '';

        copy.find('.time-line, .time-line-details, .torrent-item__viewed, svg, img').remove();

        return {
            hash: hash + '',
            label: clean(copy.text()),
            voice: core.voiceOf(clean(copy.find('.online__quality').text()))
        };
    }

    /* ---------- Запоминаем, что человек запустил ---------- */

    var session = {};
    var pressing = false; // сейчас нажимаем мы, а не человек

    // hover:enter не всплывает, но на фазе перехвата виден и на document
    document.addEventListener('hover:enter', function (e) {
        if (!pressing) autostart.cancel();

        var screen = onlineScreen();

        if (!screen) return;

        var row = $(e.target).closest('.selector')[0];

        if (!row || rowsOf(screen).index(row) === -1) return;

        if (session.activity !== screen.activity) session = { activity: screen.activity, similar: '' };

        var data = readRow(row);

        if (data.hash) session.file = data;
        else session.similar = data.label;
    }, true);

    function onPlay(e) {
        var screen = onlineScreen();
        var hash = e.data && e.data.timeline && e.data.timeline.hash;

        if (!screen) return;

        // На телевизоре нет консоли, поэтому о незнакомом источнике говорим вслух
        var giveUp = function () {
            Lampa.Noty.show(tr('quickstart_not_saved').replace('{source}', screen.component));
        };

        if (!hash || hash == 0 || session.activity !== screen.activity || !session.file) return giveUp();

        var movie = normalize(screen.movie);
        var old = records()[core.cardKey(movie)];
        var rec = {
            component: screen.component,
            at: Date.now(),
            similar: session.similar
        };

        if (core.isSerial(movie)) {
            rec.seasons = core.seasonsOf(movie, old);
            rec.voice = session.file.voice;

            var found = core.findEpisode(movie, rec.seasons, hash + '', Lampa.Utils.hash);

            if (!found) return giveUp();

            rec.season = found.season;
            rec.episode = found.episode;
        }
        else rec.label = session.file.label;

        if (screen.component === onlineMod.name) rec.state = onlineMod.read(movie);

        saveRecord(movie, rec);
    }

    /* ---------- Автозапуск: ждём список и нажимаем нужную строку ---------- */

    var autostart = (function () {
        var TICK = 150, SETTLE = 1200, LIMIT = 60000;
        var timer;

        function cancel() {
            clearInterval(timer);
        }

        function press(element) {
            pressing = true;

            try {
                Lampa.Utils.trigger(element, 'hover:focus'); // чтобы после плеера курсор был на этой строке
                Lampa.Utils.trigger(element, 'hover:enter');
            }
            finally {
                pressing = false;
            }
        }

        function explain(reason, goal) {
            var text = {
                voice: tr('quickstart_no_voice').replace('{voice}', goal.voice || goal.label),
                missing: tr(goal.episode ? 'quickstart_no_episode' : 'quickstart_no_film').replace('{episode}', goal.episode),
                similar: tr('quickstart_similar'),
                ambiguous: tr('quickstart_ambiguous')
            }[reason];

            Lampa.Noty.show(text);
        }

        function start(component, movie, goal) {
            cancel();

            var origin = Lampa.Activity.active();
            var began = Date.now();
            var screen, picked, count = -1, stable = 0;

            timer = setInterval(function () {
                var active = Lampa.Activity.active();

                if (Date.now() - began > LIMIT || $('body').hasClass('selectbox--open')) return cancel();

                if (!screen) {
                    if (active === origin) return;
                    if (!active || active.component !== component || !active.movie || active.movie.id !== movie.id) return cancel();

                    screen = active;
                }

                // «Назад» или другой экран: человек передумал
                if (active !== screen) return cancel();

                if (screen.activity.render().find('.torrent-list .empty, .torrent-list .online-empty').length) return cancel();

                var elements = rowsOf(screen);
                var next = core.decide(elements.toArray().map(readRow), goal);

                if (elements.length !== count) {
                    count = elements.length;
                    stable = Date.now();
                }

                if (next.action === 'play') {
                    cancel();
                    press(elements[next.index]);
                }
                else if (next.action === 'similar' && !picked) {
                    picked = true;
                    press(elements[next.index]);
                }
                // Список мог ещё не дорисоваться, поэтому сдаёмся не сразу
                else if (next.action === 'stop' && Date.now() - stable > SETTLE) {
                    cancel();
                    explain(next.reason, goal);
                }
            }, TICK);
        }

        return { start: start, cancel: cancel };
    })();

    /* ---------- План запуска для карточки ---------- */

    function tr(name) {
        return Lampa.Lang.translate(name);
    }

    // Lampa и плагины считают хеши по original_title, а у сериала из TMDB его нет
    function normalize(movie) {
        if (!movie.title) movie.title = movie.name;
        if (!movie.original_title) movie.original_title = movie.original_name;

        return movie;
    }

    // Что произойдёт по кнопке. null: онлайн-плагинов нет, кнопка не нужна
    function planFor(movie) {
        if (!plugins().length) return null;

        var rec = records()[core.cardKey(movie)];
        var plugin = choosePlugin(rec);
        var plan = { title: tr('quickstart_open'), component: plugin && plugin.component };

        if (!plugin || !rec || rec.component !== plugin.component) return plan;

        var road = function (season, episode) {
            var link = Lampa.Timeline.link ? Lampa.Timeline.link(movie, season, episode) : undefined;

            return Lampa.Timeline.view(core.fileHash(movie, season, episode, Lampa.Utils.hash), link);
        };

        plan.state = rec.state;
        plan.from = plan.to = rec.season || 0;

        if (core.isSerial(movie)) {
            var next = core.target(movie, rec, road, Date.now());

            if (!next) return plan;

            plan.to = next.season;
            plan.title = tr('quickstart_episode').replace('{season}', next.season).replace('{episode}', next.episode);
            plan.goal = {
                hash: core.fileHash(movie, next.season, next.episode, Lampa.Utils.hash),
                voice: rec.voice,
                similar: rec.similar,
                episode: next.episode
            };
        }
        else {
            var percent = road().percent;

            if (percent > 0 && percent < WATCHED) plan.title = tr('quickstart_resume');

            plan.goal = {
                hash: core.fileHash(movie, 0, 0, Lampa.Utils.hash),
                label: rec.label,
                similar: rec.similar
            };
        }

        return plan;
    }

    function launch(movie) {
        var plan = planFor(movie);

        if (!plan) return;
        if (!plan.component) return askPlugin(function () { launch(movie); });
        if (plan.component === onlineMod.name) onlineMod.write(movie, plan.state, plan.from, plan.to);
        if (plan.goal) autostart.start(plan.component, movie, plan.goal);

        pluginBy(plan.component).onContextLauch(movie);
    }

    /* ---------- Кнопка в карточке ---------- */

    var ICON = '<svg viewBox="0 0 24 24" fill="none" xmlns="http://www.w3.org/2000/svg">' +
        '<path d="M3 5.2v13.6c0 .9 1 1.5 1.8 1L12 15.6v3.2c0 .9 1 1.5 1.8 1l8-6.8c.6-.5.6-1.5 0-2l-8-6.8c-.8-.5-1.8.1-1.8 1v3.2L4.8 4.2c-.8-.5-1.8.1-1.8 1z" fill="currentColor"/></svg>';

    function addButton(e) {
        if (e.type !== 'complite' || !e.data || !e.data.movie) return;

        var movie = normalize(e.data.movie);
        var line = e.object.activity.render().find('.full-start-new__buttons, .full-start__buttons').eq(0);
        var start = e.link && e.link.items && e.link.items[0];
        var button = $('<div class="full-start__button selector view--quickstart">' + ICON + '<span></span></div>');

        button.on('hover:enter', function () {
            launch(movie);
        }).on('hover:focus', function () {
            if (start) start.last = button[0];
        });

        function refresh() {
            var plan = planFor(movie);

            if (!plan) return button.detach();

            button.find('span').text(plan.title);

            if (line.children()[0] !== button[0]) line.prepend(button);
        }

        refresh();

        if (!start) return;

        if (!start.last && button.parent().length) start.last = button[0];

        // Lampa шлёт это событие при каждом возврате в карточку: пора обновить номер серии
        if (start.use) start.use({ onGroupButtons: refresh });
    }

    /* ---------- Пункт в меню постера ---------- */

    // У карточки с постера нет ни сезонов, ни imdb_id
    function complete(card, done) {
        var source = card.source || 'tmdb';

        if (source !== 'tmdb' && source !== 'cub') return done(card);

        var active = true;
        var finish = function (json) {
            if (!active) return;

            active = false;

            Lampa.Loading.stop();

            if (json && json.id) {
                json = $.extend({}, card, json);
                json.imdb_id = json.imdb_id || (json.external_ids || {}).imdb_id;
            }

            done(json && json.id ? normalize(json) : card);
        };

        Lampa.Loading.start(function () {
            active = false;

            Lampa.Loading.stop();
        });

        Lampa.Api.sources.tmdb.get(
            (core.isSerial(card) ? 'tv/' : 'movie/') + card.id + '?append_to_response=external_ids,alternative_titles',
            {}, finish, function () { finish(); }
        );
    }

    function addMenu() {
        var menu = Lampa.Maker && Lampa.Maker.map && Lampa.Maker.map('Card').Menu;

        if (!menu) return;

        var before = menu.onMenu;

        menu.onMenu = function (items, html, data) {
            if (before) before.apply(this, arguments);

            if (!data || !data.id || !(data.title || data.name)) return;

            var card = normalize($.extend({}, data));
            var plan = planFor(card);

            if (plan) items.unshift({
                title: plan.title,
                onSelect: function () {
                    complete(card, launch);
                }
            });
        };
    }

    /* ---------- Старт ---------- */

    function init() {
        Lampa.Lang.add({
            quickstart_open: {
                ru: 'Смотреть сразу',
                uk: 'Дивитися одразу',
                en: 'Watch now'
            },
            quickstart_resume: {
                ru: 'Продолжить',
                uk: 'Продовжити',
                en: 'Continue'
            },
            quickstart_episode: {
                ru: 'Продолжить: сезон {season}, серия {episode}',
                uk: 'Продовжити: сезон {season}, серія {episode}',
                en: 'Continue: season {season}, episode {episode}'
            },
            quickstart_source: {
                ru: 'Чем смотреть? Запомню выбор',
                uk: 'Чим дивитися? Запам\'ятаю вибір',
                en: 'Which source? It will be remembered'
            },
            quickstart_not_saved: {
                ru: 'Быстрый запуск не смог запомнить просмотр ({source})',
                uk: 'Швидкий запуск не зміг запам\'ятати перегляд ({source})',
                en: 'Quick start could not remember this one ({source})'
            },
            quickstart_no_voice: {
                ru: 'Озвучка «{voice}» не найдена, выберите другую',
                uk: 'Озвучення «{voice}» не знайдено, виберіть інше',
                en: 'Voice "{voice}" was not found, choose another one'
            },
            quickstart_no_episode: {
                ru: 'Серии {episode} пока нет в источнике',
                uk: 'Серії {episode} поки немає в джерелі',
                en: 'The source has no episode {episode} yet'
            },
            quickstart_no_film: {
                ru: 'Фильм в источнике не найден',
                uk: 'Фільм у джерелі не знайдено',
                en: 'The source has no such film'
            },
            quickstart_similar: {
                ru: 'Есть похожие названия, выберите нужное',
                uk: 'Є схожі назви, виберіть потрібну',
                en: 'Several similar titles, choose the right one'
            },
            quickstart_ambiguous: {
                ru: 'Подходит несколько вариантов, выберите нужный',
                uk: 'Підходить кілька варіантів, виберіть потрібний',
                en: 'Several options match, choose one'
            }
        });

        Lampa.Listener.follow('full', addButton);
        Lampa.Player.listener.follow('create', onPlay);

        addMenu();
    }

    if (window.appready) init();
    else Lampa.Listener.follow('app', function (e) {
        if (e.type === 'ready') init();
    });
})();
