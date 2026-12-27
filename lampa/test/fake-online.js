/*
 * Тестовый источник. Повторяет снаружи online_mod (экран, строки, ключи хранилища, вызов плеера),
 * но ничего не ищет и никуда не ходит. Поведение задаёт window.fakeOnline.
 * window.fakeOnline.addOther() ставит второй плагин с разметкой Online Prestige.
 */
(function () {
    'use strict';

    var config = window.fakeOnline = {
        delay: 300,
        seasons: { 1: 3, 2: 4 },
        voices: ['Студия А', 'Студия Б'],
        similars: [],
        opened: 0
    };

    // Строка Online Prestige: полоса прогресса внутри, озвучка отдельно не подписана
    function rowPrestige(title, view) {
        var line = $('<div class="online-prestige online-prestige--full selector"><div class="online-prestige__body">' +
            '<div class="online-prestige__title"></div><div class="online-prestige__timeline"></div></div></div>');

        line.find('.online-prestige__title').text(title);
        if (!config.unknown) line.find('.online-prestige__timeline').append(Lampa.Timeline.render(view));

        return line;
    }

    function row(title, quality) {
        return $('<div class="online selector"><div class="online__body"><div class="online__title"></div>' +
            '<div class="online__quality"></div></div></div>')
            .find('.online__title').text(title).end()
            .find('.online__quality').text(quality).end();
    }

    function component(object) {
        var self = this;
        var files = new Lampa.Explorer(object);
        var filter = new Lampa.Filter(object);
        var scroll = new Lampa.Scroll({ mask: true, over: true });
        var balanser = Lampa.Storage.get('online_mod_balanser', 'fake') + '';
        var saved = 'online_mod_choice_' + balanser;
        var choice = Object.assign({ season: 0, voice: 0, voice_name: '', season_id: '' },
            Lampa.Storage.cache(saved, 500, {})[object.movie.id]);
        var last, timer;

        this.create = function () {
            var line = filter.render();

            line.find('.filter--search').addClass('selector');
            scroll.body().addClass('torrent-list');
            files.appendHead(line);
            files.appendFiles(scroll.render());
            config.opened++;
            this.activity.loader(true);
            timer = setTimeout(config.similars.length ? similars : list, config.delay);

            return files.render();
        };

        // Для теста: то же, что выбор в фильтре
        config.choose = function (type, index) {
            choice[type] = index;
            if (type === 'voice') choice.voice_name = config.voices[index];
            if (type === 'season') choice.season_id = Object.keys(config.seasons)[index];

            var data = Lampa.Storage.cache(saved, 500, {});
            data[object.movie.id] = choice;
            Lampa.Storage.set(saved, data);
            list();
        };

        function append(item, enter) {
            item.on('hover:focus', function (e) {
                last = e.target;
                scroll.update($(e.target), true);
            }).on('hover:enter', enter);
            scroll.append(item);
        }

        function similars() {
            self.activity.loader(false);
            config.similars.forEach(function (title) {
                append(row(title, '2020'), function () {
                    scroll.clear();
                    self.activity.loader(true);
                    timer = setTimeout(list, config.delay);
                });
            });
            self.start();
        }

        function list() {
            var serial = Boolean(object.movie.name);
            var numbers = Object.keys(config.seasons);
            var title = object.movie.original_title;

            if (!numbers[choice.season]) choice.season = 0;
            if (choice.voice_name) choice.voice = Math.max(0, config.voices.indexOf(choice.voice_name));
            if (choice.season_id) choice.season = Math.max(0, numbers.indexOf(choice.season_id));

            choice.source = 0;
            Lampa.Storage.set('online_mod_filter', choice);

            var season = +numbers[choice.season];
            var items = serial ? Array.from({ length: config.seasons[season] }, function (_, i) {
                return {
                    title: 'S' + season + ' / Серия ' + (i + 1),
                    quality: '360p ~ 1080p / ' + config.voices[choice.voice],
                    hash: [season, season > 10 ? ':' : '', i + 1, title].join('')
                };
            }) : config.voices.map(function (voice) {
                return { title: voice, quality: '360p ~ 1080p', hash: title };
            });

            var other = object.component !== 'online_mod';

            scroll.clear();
            self.activity.loader(false);

            // У Prestige первой идёт строка с историей, серии в ней нет
            if (other) append($('<div class="online-prestige online-prestige-watched selector">История</div>'), function () {});

            items.forEach(function (item) {
                var view = Lampa.Timeline.view(Lampa.Utils.hash(item.hash));
                var element = other ? rowPrestige(item.title, view) : row(item.title, item.quality).append(Lampa.Timeline.render(view));

                element.find('.online__quality').append(Lampa.Timeline.details(view, ' / '));
                append(element, function () {
                    Lampa.Player.play({ url: 'http://localhost/none.mp4', title: item.title, timeline: view });
                });
            });
            self.start();
        }

        this.start = function () {
            if (Lampa.Activity.active().activity !== this.activity) return;

            Lampa.Controller.add('content', {
                toggle: function () {
                    Lampa.Controller.collectionSet(scroll.render(), files.render());
                    Lampa.Controller.collectionFocus(last || false, scroll.render());
                },
                up: function () { Navigator.move('up'); },
                down: function () { Navigator.move('down'); },
                back: function () { Lampa.Activity.backward(); }
            });
            Lampa.Controller.toggle('content');
        };

        this.render = function () { return files.render(); };
        this.pause = function () {};
        this.stop = function () {};
        this.destroy = function () {
            clearTimeout(timer);
            files.destroy();
            scroll.destroy();
        };
    }

    function open(name) {
        return function (movie) {
            Lampa.Component.add(name, component);
            Lampa.Activity.push({
                url: '', title: 'Онлайн', component: name, page: 1,
                search: movie.title, search_one: movie.title, search_two: movie.original_title, movie: movie
            });
        };
    }

    function register(name, title) {
        Lampa.Manifest.plugins = {
            type: 'video', name: title, component: name,
            onContextMenu: function () { return { name: 'Смотреть', description: '' }; },
            onContextLauch: open(name)
        };
    }

    register('online_mod', 'Тестовый источник');

    config.addOther = function () {
        register('other_online', 'Другой источник');
    };

    Lampa.Listener.follow('full', function (e) {
        if (e.type !== 'complite') return;

        var button = $('<div class="full-start__button selector view--online_mod"><span>Тестовый источник</span></div>');

        button.on('hover:enter', function () { open('online_mod')(e.data.movie); });
        e.object.activity.render().find('.view--torrent').after(button);
    });
})();
