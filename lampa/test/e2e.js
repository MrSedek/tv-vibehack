'use strict'

/*
 * Сквозная проверка в настоящей Lampa с тестовым источником.
 *   LAMPA_DIR=/путь/lampa-source/build/github/lampa node lampa/test/e2e.js
 * Наружу запросов нет: TMDB подменён, остальное заблокировано.
 */

const fs = require('fs')
const http = require('http')
const path = require('path')
const assert = require('assert')
const { chromium } = require('playwright')

const ROOT = process.env.LAMPA_DIR
if (!ROOT) throw new Error('LAMPA_DIR is not set')

const SHOTS = process.env.SHOTS
const PLUGIN = process.env.PLUGIN || path.join(__dirname, '../quickstart.js')
const FAKE = path.join(__dirname, 'fake-online.js')

const show = {
    id: 7, name: 'Тестовый сериал', original_name: 'Test Show', overview: 'Описание', number_of_seasons: 2,
    number_of_episodes: 7, first_air_date: '2020-01-01', genres: [], vote_average: 8, status: 'Ended',
    production_countries: [], production_companies: [], external_ids: { imdb_id: 'tt0000007' },
    seasons: [{ season_number: 0, episode_count: 2 }, { season_number: 1, episode_count: 3 }, { season_number: 2, episode_count: 4 }],
}
const film = {
    id: 7, title: 'Тестовый фильм', original_title: 'Test Film', overview: 'Описание', release_date: '2020-01-01',
    genres: [], vote_average: 7, runtime: 100, status: 'Released', production_countries: [], production_companies: [], external_ids: { imdb_id: 'tt0000008' },
}

const TYPES = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml' }

function serve() {
    const server = http.createServer((req, res) => {
        const name = path.normalize(decodeURIComponent(new URL(req.url, 'http://x').pathname))
        const file = path.join(ROOT, name === '/' ? 'index.html' : name)
        if (!file.startsWith(ROOT) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) return res.writeHead(404).end()
        res.writeHead(200, { 'content-type': TYPES[path.extname(file)] || 'application/octet-stream' })
        fs.createReadStream(file).pipe(res)
    })
    return new Promise((done) => server.listen(0, '127.0.0.1', () => done(server)))
}

async function open(browser, port) {
    const page = await browser.newPage({ viewport: { width: 1280, height: 720 }, deviceScaleFactor: SHOTS ? 2 : 1 })
    const errors = []
    page.on('pageerror', (e) => errors.push(e))

    await page.route('**/*', (route) => {
        const url = new URL(route.request().url())
        if (url.port === String(port)) return route.continue()
        if (!['xhr', 'fetch'].includes(route.request().resourceType())) return route.abort()
        const hit = url.href.match(/\/3\/(tv|movie)\/7(\?|$)/)
        // Служебные списки Lampa ждёт массивами
        const list = /^\/(blocked|lgbt\.json|api\/plugins\/blacklist)$/.test(url.pathname)
        const json = list ? [] : !hit ? { results: [], cast: [], crew: [], episodes: [] } : hit[1] === 'tv' ? show : film
        return route.fulfill({ json, headers: { 'access-control-allow-origin': '*' } })
    })
    await page.addInitScript(() => {
        localStorage.setItem('language', 'ru')
        localStorage.setItem('tmdb_lang', 'ru')
        window.lampa_settings = { account_use: false, socket_use: false, plugins_store: false }
    })
    await page.goto(`http://127.0.0.1:${port}/`)
    await page.waitForFunction(() => window.appready, null, { timeout: 30000 })
    await page.addScriptTag({ path: FAKE })
    await page.addScriptTag({ path: PLUGIN })
    await page.evaluate(() => {
        window.played = []
        window.notes = []
        Lampa.Player.listener.follow('create', (e) => {
            window.last = e.data
            window.played.push(e.data.title)
            e.abort()
        })
        const show = Lampa.Noty.show
        Lampa.Noty.show = function (text) { window.notes.push(text); return show.apply(this, arguments) }
    })
    // Стартовый экран открывается с задержкой и иначе ляжет поверх карточки
    await page.waitForFunction(() => Lampa.Activity.active() && Lampa.Activity.active().activity, null, { timeout: 15000 })

    const t = {
        page, errors,
        async card(method) {
            await page.evaluate(([method, card]) => Lampa.Activity.push({
                url: '', component: 'full', id: 7, method, source: 'tmdb', card,
            }), [method, method === 'tv' ? show : film])
            await page.waitForFunction(() => {
                const a = Lampa.Activity.active()
                return a.component === 'full' && a.activity.render().find('.button--play').length
            }, null, { timeout: 8000 })
            await page.waitForTimeout(300)
        },
        button: () => page.evaluate(() => {
            const b = Lampa.Activity.active().activity.render().find('.view--quickstart')
            return b.length ? { text: b.find('span').text(), focus: b.hasClass('focus'), first: b.index() === 0 } : null
        }),
        enter: () => page.keyboard.press('Enter'),
        back: async () => { await page.evaluate(() => Lampa.Activity.backward()); await page.waitForTimeout(400) },
        set: (values) => page.evaluate((v) => Object.assign(window.fakeOnline, v), values),
        choose: (type, index) => page.evaluate(([a, b]) => window.fakeOnline.choose(a, b), [type, index]),
        rows: () => page.waitForFunction(() => Lampa.Activity.active().activity.render().find('.torrent-list .selector').length),
        // Человек сам нажимает строку
        press: (n) => page.evaluate((n) => {
            Lampa.Utils.trigger(Lampa.Activity.active().activity.render().find('.torrent-list .selector')[n], 'hover:enter')
        }, n),
        progress: (percent) => page.evaluate((p) => window.last.timeline.handler(p, p * 10, 1000), percent),
        played: () => page.evaluate(() => window.played.splice(0)),
        notes: () => page.evaluate(() => window.notes.splice(0)),
        wait: (ms) => page.waitForTimeout(ms),
        shot: (name) => SHOTS && page.screenshot({ path: path.join(SHOTS, name + '.png') }),
    }
    return t
}

// Человек открывает список через штатный пункт источника и запускает строку
async function manual(t, method, { voice, season, row }) {
    await t.card(method)
    await t.page.evaluate(() => Lampa.Utils.trigger(Lampa.Activity.active().activity.render().find('.view--online_mod')[0], 'hover:enter'))
    await t.rows()
    if (voice !== undefined) await t.choose('voice', voice)
    if (season !== undefined) await t.choose('season', season)
    await t.press(row)
}

const SETTLED = 2200 // список + пауза, после которой плагин сдаётся

const tests = {
    async 'первый запуск ручной, второй одним нажатием'(t) {
        await t.card('tv')
        assert.deepEqual(await t.button(), { text: 'Смотреть сразу', focus: true, first: true })
        await t.enter()
        await t.rows()
        await t.wait(SETTLED)
        assert.deepEqual(await t.played(), [], 'без записи ничего не запускаем')
        await t.choose('voice', 1)
        await t.press(1)
        assert.deepEqual(await t.played(), ['S1 / Серия 2'])
        await t.progress(40)
        await t.back()
        assert.deepEqual(await t.button(), { text: 'Продолжить: сезон 1, серия 2', focus: true, first: true })
        await t.shot('card')
        await t.enter()
        await t.wait(800)
        assert.deepEqual(await t.played(), ['S1 / Серия 2'])
        const voice = await t.page.evaluate(() => Lampa.Storage.get('online_mod_filter', '{}').voice_name)
        assert.equal(voice, 'Студия Б')
        assert.deepEqual(await t.notes(), [])
    },

    async 'после досмотренной следующая, в том числе из нового сезона'(t) {
        await manual(t, 'tv', { row: 1 })
        await t.progress(95)
        await t.back()
        assert.equal((await t.button()).text, 'Продолжить: сезон 1, серия 3')
        await t.enter()
        await t.wait(800)
        await t.progress(95)
        await t.back()
        assert.equal((await t.button()).text, 'Продолжить: сезон 2, серия 1')
        await t.enter()
        await t.wait(800)
        assert.deepEqual(await t.played(), ['S1 / Серия 2', 'S1 / Серия 3', 'S2 / Серия 1'])
    },

    async 'после финала открывается список без автозапуска'(t) {
        await manual(t, 'tv', { season: 1, row: 3 })
        await t.progress(95)
        await t.played()
        await t.back()
        assert.equal((await t.button()).text, 'Смотреть сразу')
        await t.enter()
        await t.rows()
        await t.wait(SETTLED)
        assert.deepEqual(await t.played(), [])
    },

    async 'меню постера запускает ту же серию'(t) {
        await manual(t, 'tv', { voice: 1, row: 0 })
        await t.progress(95)
        await t.played()
        await t.page.evaluate((show) => {
            const card = Lampa.Maker.make('Card', { id: 7, name: show.name, original_name: show.original_name, first_air_date: '2020-01-01', source: 'tmdb' })
            card.create()
            $('body').append(card.render())
            Lampa.Utils.trigger(card.render(true), 'hover:long')
        }, show)
        await t.wait(500)
        const items = await t.page.$$eval('.selectbox .selectbox-item__title', (els) => els.map((e) => e.textContent))
        assert.equal(items[0], 'Продолжить: сезон 1, серия 2')
        await t.shot('menu')
        await t.enter()
        await t.wait(1500)
        assert.deepEqual(await t.played(), ['S1 / Серия 2'])
    },

    async 'фильм: запоминается озвучка, запись сериала с тем же id не мешает'(t) {
        await manual(t, 'tv', { row: 0 })
        await t.back()
        await manual(t, 'movie', { row: 1 })
        await t.progress(30)
        await t.played()
        await t.back()
        assert.equal((await t.button()).text, 'Продолжить')
        await t.enter()
        await t.wait(800)
        assert.deepEqual(await t.played(), ['Студия Б'])
    },

    async 'похожие названия: первый раз выбирает человек, потом сами'(t) {
        await t.set({ similars: ['Тест', 'Тестовый сериал'] })
        await t.card('tv')
        await t.enter()
        await t.rows()
        await t.press(1)
        await t.wait(500)
        await t.press(0)
        assert.deepEqual(await t.played(), ['S1 / Серия 1'])
        await t.back()
        await t.enter()
        await t.wait(1300)
        assert.deepEqual(await t.played(), ['S1 / Серия 1'])
        await t.back()
        await t.set({ similars: ['Тест', 'Другой'] })
        await t.enter()
        await t.wait(SETTLED)
        assert.deepEqual(await t.played(), [])
        assert.deepEqual(await t.notes(), ['Есть похожие названия, выберите нужное'])
    },

    async 'озвучка пропала: остаётся список и сообщение'(t) {
        await manual(t, 'tv', { voice: 1, row: 0 })
        await t.played()
        await t.back()
        await t.set({ voices: ['Студия А', 'Студия В'] })
        await t.enter()
        await t.wait(SETTLED)
        assert.deepEqual(await t.played(), [])
        assert.deepEqual(await t.notes(), ['Озвучка «Студия Б» не найдена, выберите другую'])
    },

    async 'серии ещё нет: остаётся список и сообщение'(t) {
        await manual(t, 'tv', { row: 1 })
        await t.progress(95)
        await t.played()
        await t.back()
        await t.set({ seasons: { 1: 2 } })
        await t.enter()
        await t.wait(SETTLED)
        assert.deepEqual(await t.played(), [])
        assert.deepEqual(await t.notes(), ['Серии 3 пока нет в источнике'])
    },

    async 'несколько плагинов: источник спрашивают один раз'(t) {
        await t.page.evaluate(() => window.fakeOnline.addOther())
        await t.card('tv')
        assert.deepEqual(await t.button(), { text: 'Смотреть сразу', focus: true, first: true })
        await t.enter()
        await t.wait(400)
        const items = await t.page.$$eval('.selectbox .selectbox-item__title', (els) => els.map((e) => e.textContent))
        assert.deepEqual(items, ['Тестовый источник', 'Другой источник'])
        await t.shot('sources')
        await t.page.keyboard.press('ArrowDown')
        await t.enter()
        await t.rows()
        await t.press(2)
        assert.deepEqual(await t.played(), ['S1 / Серия 2'])
        await t.back()
        assert.equal((await t.button()).text, 'Продолжить: сезон 1, серия 2')
        await t.enter()
        await t.wait(800)
        assert.deepEqual(await t.played(), ['S1 / Серия 2'])
        assert.equal(await t.page.evaluate(() => Lampa.Activity.active().component), 'other_online')
        // Для новой карточки источник уже известен
        await t.back()
        await t.card('movie')
        await t.enter()
        await t.rows()
        assert.equal(await t.page.evaluate(() => Lampa.Activity.active().component), 'other_online')
    },

    async 'источник с незнакомым списком: честно говорим, что не запомнили'(t) {
        await t.page.evaluate(() => window.fakeOnline.addOther())
        await t.set({ unknown: true })
        await t.card('tv')
        await t.enter()
        await t.wait(400)
        await t.page.keyboard.press('ArrowDown')
        await t.enter()
        await t.rows()
        await t.press(1)
        assert.deepEqual(await t.played(), ['S1 / Серия 1'])
        assert.deepEqual(await t.notes(), ['Быстрый запуск не смог запомнить просмотр (other_online)'])
    },

    async '«Назад» и ручное нажатие отменяют автозапуск'(t) {
        await manual(t, 'tv', { row: 1 })
        await t.played()
        await t.back()
        await t.set({ delay: 1000 })
        await t.enter()
        await t.wait(400)
        await t.page.keyboard.press('Escape')
        await t.back().catch(() => {})
        await t.wait(1500)
        assert.deepEqual(await t.played(), [])
        // Список открыт заново самим человеком: старый автозапуск не должен ожить
        await manual(t, 'tv', { row: 0 })
        await t.wait(SETTLED)
        assert.deepEqual(await t.played(), ['S1 / Серия 1'])
    },
}

async function main() {
    const server = await serve()
    const browser = await chromium.launch()
    const only = process.argv[2]
    let failed = 0

    await Promise.all(Object.entries(tests).filter(([name]) => !only || name.includes(only)).map(async ([name, run]) => {
        const context = await browser.newContext()
        let t
        try {
            t = await open(context, server.address().port)
            await run(t)
            assert.deepEqual(t.errors.filter((e) => /quickstart/.test(e.stack)), [])
            console.log('ok   ', name)
        } catch (e) {
            failed++
            if (t) await t.shot('fail-' + failed)
            console.log('FAIL ', name, '\n      ', e.stack.split('\n').slice(0, 12).join('\n       '))
        }
        await context.close()
    }))

    await browser.close()
    server.close()
    if (failed) process.exitCode = 1
}

main()
