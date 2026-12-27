# Lampa Quick Start Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A Lampa plugin that starts the right episode or film in one press, on top of whatever online plugin is installed.

**Architecture:** One ES5 file. A pure `core` object (episode maths, record handling, "what to do with this list") has no DOM and is unit-tested in Node. A thin UI layer feeds it rows read from the online plugin's screen and presses the row it picks.

**Tech Stack:** Plain ES5, `node:test`, Playwright (preinstalled) against a local Lampa build.

**Spec:** `docs/superpowers/specs/2026-12-27-lampa-quickstart-design.md`

## Global Constraints

- ES5 only, no build step, no dependencies.
- No site names, parsing or stream extraction anywhere in the plugin.
- An episode counts as watched from 90 %.
- When in doubt, leave the ordinary list on screen; never start a guess.
- Back during loading cancels the autostart.

## Review Focus

- The source numbers episodes differently from TMDB: target row absent, list stays, a message says so.
- Back or another screen while the source is still loading: nothing starts later.
- A film and a series share a TMDB id: their records do not mix.
- Several similar titles: first time the person picks, afterwards the same one is picked.
- The remembered voice is gone: list stays, a message names the voice.

---

### Task 1: Core logic

**Files:**
- Create: `lampa/quickstart.js`
- Test: `lampa/test/core.test.js`

**Interfaces:**
- Produces (`module.exports` in Node, closure variable `core` in Lampa):
  - `isSerial(movie): boolean`, `cardKey(movie): 'tv_1' | 'movie_1'`
  - `seasonsOf(movie, rec): [[season, count]]`, specials (season 0) excluded
  - `fileHash(movie, season, episode, hash): string`, with `:` for seasons above 10, so 11x5 is not 1x15
  - `findEpisode(movie, seasons, wanted, hash): {season, episode} | null`
  - `target(movie, rec, view, now): {season, episode} | null`, where `view(season, episode)` returns `{percent, updated}`
  - `shiftChoice(choice, from, to): choice`
  - `voiceOf(text): string`
  - `decide(rows, goal): {action: 'play'|'similar'|'wait'|'stop', index?, reason?}` with rows `{hash, label, voice}` and goal `{hash, label, voice, similar}`

- [ ] **Step 1:** Write `core.test.js` covering: unfinished episode is continued; 90 % moves on; season rollover; unaired next episode gives `null`; newer launch beats older timeline; no record gives `null`; film and series with the same id get different keys; season 11 episode 5 not mixed up with 1x15; `findEpisode` round trip; `shiftChoice` moves `season` and `season_id`; `voiceOf('360p ~ 1080p / Studio / id: 1') === 'Studio'`; every `decide` outcome (single match, wrong voice, film with several voices, similar known/unknown, empty list, episode missing).
- [ ] **Step 2:** `node --test lampa/test/core.test.js`, expected FAIL (module missing).
- [ ] **Step 3:** Implement `core`.
- [ ] **Step 4:** Same command, expected PASS.
- [ ] **Step 5:** Commit.

### Task 2: Lampa layer

**Files:**
- Modify: `lampa/quickstart.js`
- Create: `lampa/test/e2e.js`, `lampa/test/fake-online.js`

**Interfaces:**
- Consumes: `core` from Task 1.
- Produces: card button `.view--quickstart`, poster menu item, storage keys `quickstart_records` and `quickstart_component`.
- `fake-online.js` imitates `online_mod`: component name, manifest entry, row markup, storage keys, player call. It plays a local file and makes no outside requests. `e2e.js` needs `LAMPA_DIR` (a built Lampa) and mocks TMDB.

- [ ] **Step 1:** Write `e2e.js` scenarios: first launch is manual and recorded; second launch from the card starts the same episode in one press; after 95 % the next episode starts; season rollover; poster menu starts it too; film voice remembered; similar title remembered; missing voice and missing episode leave the list with a message; Back during loading starts nothing.
- [ ] **Step 2:** `LAMPA_DIR=… node lampa/test/e2e.js`, expected FAIL (no button).
- [ ] **Step 3:** Implement the UI layer.
- [ ] **Step 4:** Same command, expected PASS; look at a screenshot of the card.
- [ ] **Step 5:** Commit.

### Task 3: Real `online_mod` and docs

**Files:**
- Create: `lampa/README.md`
- Modify: `README.md` (one row in the table)

- [ ] **Step 1:** Load the public `online_mod.js` in the local Lampa and check that its manifest entry, screen and storage keys are the ones the UI layer expects.
- [ ] **Step 2:** Write the README in Russian: what it does, install link, limits, how to run tests.
- [ ] **Step 3:** Run both test files again, commit, push.
