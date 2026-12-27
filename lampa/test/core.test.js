'use strict'

const test = require('node:test')
const assert = require('node:assert')
const core = require('../quickstart.js')

// Same algorithm as Lampa.Utils.hash
function hash(input) {
    const str = (input || '') + ''
    let h = 0
    for (let i = 0; i < str.length; i++) {
        h = (h << 5) - h + str.charCodeAt(i)
        h = h & h
    }
    return Math.abs(h) + ''
}

const NOW = Date.parse('2026-12-27T12:00:00Z')

const show = {
    id: 7,
    name: 'Шоу',
    original_name: 'Show',
    original_title: 'Show',
    number_of_seasons: 2,
    seasons: [
        { season_number: 0, episode_count: 5 },
        { season_number: 1, episode_count: 3 },
        { season_number: 2, episode_count: 4 },
    ],
}
const film = { id: 7, title: 'Фильм', original_title: 'Film' }

// marks: {'1x2': [percent, updated]}
const viewer = (marks) => (s, e) => {
    const m = marks[s + 'x' + e] || [0, 0]
    return { percent: m[0], updated: m[1] }
}
const rec = (season, episode, at = 100) => ({ season, episode, at })

test('film and series with the same id have different keys', () => {
    assert.equal(core.cardKey(show), 'tv_7')
    assert.equal(core.cardKey(film), 'movie_7')
})

test('specials are not seasons, record fills in for a short card', () => {
    assert.deepEqual(core.seasonsOf(show), [[1, 3], [2, 4]])
    assert.deepEqual(core.seasonsOf({ id: 7, name: 'Шоу' }, { seasons: [[1, 3]] }), [[1, 3]])
})

test('unfinished episode is continued', () => {
    assert.deepEqual(core.target(show, rec(1, 2), viewer({ '1x2': [40, 200] }), NOW), { season: 1, episode: 2 })
})

test('launched but not reported by the player: same episode again', () => {
    assert.deepEqual(core.target(show, rec(1, 2), viewer({}), NOW), { season: 1, episode: 2 })
})

test('90 % counts as watched', () => {
    assert.deepEqual(core.target(show, rec(1, 1), viewer({ '1x1': [89, 200] }), NOW), { season: 1, episode: 1 })
    assert.deepEqual(core.target(show, rec(1, 1), viewer({ '1x1': [90, 200] }), NOW), { season: 1, episode: 2 })
})

test('after the last episode of a season comes the next season', () => {
    assert.deepEqual(core.target(show, rec(1, 3), viewer({ '1x3': [95, 200] }), NOW), { season: 2, episode: 1 })
})

test('nothing after the finale', () => {
    assert.equal(core.target(show, rec(2, 4), viewer({ '2x4': [95, 200] }), NOW), null)
})

test('episode that has not aired yet is not a target', () => {
    const next = (air_date) => ({ ...show, next_episode_to_air: { season_number: 2, episode_number: 3, air_date } })
    const view = viewer({ '2x2': [95, 200] })
    assert.equal(core.target(next('2027-01-05'), rec(2, 2), view, NOW), null)
    assert.deepEqual(core.target(next('2026-12-20'), rec(2, 2), view, NOW), { season: 2, episode: 3 })
})

test('the most recent action wins', () => {
    const view = viewer({ '1x3': [95, 500], '1x1': [50, 300] })
    assert.deepEqual(core.target(show, rec(1, 1, 100), view, NOW), { season: 2, episode: 1 })
    assert.deepEqual(core.target(show, rec(1, 1, 900), view, NOW), { season: 1, episode: 1 })
})

test('no record or a film: no episode target', () => {
    assert.equal(core.target(show, null, viewer({ '1x1': [50, 1] }), NOW), null)
    assert.equal(core.target(film, { at: 1 }, viewer({}), NOW), null)
})

test('source has more episodes in the season than TMDB: keep counting', () => {
    assert.deepEqual(core.target(show, rec(1, 5), viewer({ '1x5': [95, 200] }), NOW), { season: 1, episode: 6 })
})

test('unknown season length still moves to the next episode', () => {
    assert.deepEqual(core.target({ id: 1, name: 'x' }, rec(1, 9), viewer({ '1x9': [99, 200] }), NOW), { season: 1, episode: 10 })
})

test('fileHash: season 11 episode 5 is not season 1 episode 15', () => {
    assert.equal(core.fileHash(film, 0, 0, hash), hash('Film'))
    assert.equal(core.fileHash(show, 2, 5, hash), hash('25Show'))
    assert.equal(core.fileHash(show, 11, 5, hash), hash('11:5Show'))
    assert.notEqual(core.fileHash(show, 11, 5, hash), core.fileHash(show, 1, 15, hash))
})

test('findEpisode is the inverse of fileHash, also past the known length', () => {
    const seasons = core.seasonsOf(show)
    assert.deepEqual(core.findEpisode(show, seasons, hash('24Show'), hash), { season: 2, episode: 4 })
    assert.deepEqual(core.findEpisode(show, seasons, hash('112Show'), hash), { season: 1, episode: 12 })
    assert.equal(core.findEpisode(show, seasons, '123', hash), null)
})

test('shiftChoice moves the season and drops the source index', () => {
    const choice = { season: 0, season_id: '1', voice: 3, voice_name: 'Studio', source: 4 }
    assert.deepEqual(core.shiftChoice(choice, 1, 1), { season: 0, season_id: '1', voice: 3, voice_name: 'Studio' })
    assert.deepEqual(core.shiftChoice(choice, 1, 2), { season: 1, season_id: '2', voice: 3, voice_name: 'Studio' })
    assert.deepEqual(core.shiftChoice({ season: 0, season_id: '' }, 1, 2), { season: 1, season_id: '2' })
    assert.deepEqual(core.shiftChoice({ season: 0, season_id: 'abc' }, 1, 2), { season: 1, season_id: '' })
    assert.deepEqual(core.shiftChoice({ season: 2 }, 3, 1), { season: 0 })
    assert.equal(choice.source, 4)
})

test('voiceOf takes the first part after the quality', () => {
    assert.equal(core.voiceOf('360p ~ 1080p / Studio / id: 1'), 'Studio')
    assert.equal(core.voiceOf('360p ~ 1080p'), '')
})

const row = (h, label = '', voice = '') => ({ hash: h, label, voice })

test('decide: series', () => {
    const goal = { hash: '5', voice: 'A' }
    assert.deepEqual(core.decide([row('4', '', 'A'), row('5', '', 'A')], goal), { action: 'play', index: 1 })
    assert.deepEqual(core.decide([row('4', '', 'B'), row('5', '', 'B')], goal), { action: 'stop', reason: 'voice' })
    assert.deepEqual(core.decide([row('4', '', 'A')], goal), { action: 'stop', reason: 'missing' })
    assert.deepEqual(core.decide([], goal), { action: 'wait' })
    assert.deepEqual(core.decide([row('5'), row('5')], { hash: '5' }), { action: 'stop', reason: 'ambiguous' })
    assert.deepEqual(core.decide([row('5')], { hash: '5', voice: 'A' }), { action: 'play', index: 0 })
    assert.deepEqual(core.decide([row('5', '', 'A'), row('5', '', 'B')], { hash: '5', voice: 'B' }), { action: 'play', index: 1 })
})

test('decide: film variants are told apart by label', () => {
    const rows = [row('9', 'Dub'), row('9', 'Original')]
    assert.deepEqual(core.decide(rows, { hash: '9', label: 'Original' }), { action: 'play', index: 1 })
    assert.deepEqual(core.decide(rows, { hash: '9', label: 'Studio' }), { action: 'stop', reason: 'voice' })
})

test('decide: similar titles', () => {
    const rows = [row('', 'Film 1999'), row('', 'Film 2020')]
    assert.deepEqual(core.decide(rows, { hash: '9', similar: 'Film 2020' }), { action: 'similar', index: 1 })
    assert.deepEqual(core.decide(rows, { hash: '9', similar: '' }), { action: 'stop', reason: 'similar' })
    assert.deepEqual(core.decide(rows, { hash: '9', similar: 'Other' }), { action: 'stop', reason: 'similar' })
})
