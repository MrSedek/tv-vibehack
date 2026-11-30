// End-to-end test: the real server.py plus plugin.js running in a fake Lampa.
// Run: node --test lampa-remote/tests/test_plugin.mjs
import { test, before, after } from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import http from 'node:http';
import vm from 'node:vm';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SERVER = path.join(HERE, '..', 'server.py');

let server;
let base;

function httpRequest(method, url, body, headers = {}) {
  if (body != null) headers = { ...headers, 'Content-Length': Buffer.byteLength(body) };
  return new Promise((resolve, reject) => {
    const req = http.request(url, { method, headers }, (res) => {
      let data = '';
      res.setEncoding('utf8');
      res.on('data', (c) => (data += c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, text: data }));
    });
    req.on('error', reject);
    if (body != null) req.write(body);
    req.end();
  });
}

const getJson = async (p) => JSON.parse((await httpRequest('GET', base + p)).text);
const postJson = async (p, obj) =>
  JSON.parse((await httpRequest('POST', base + p, JSON.stringify(obj), { 'Content-Type': 'application/json' })).text);

async function waitFor(fn, what, ms = 4000) {
  const end = Date.now() + ms;
  let last;
  while (Date.now() < end) {
    try {
      last = await fn();
      if (last) return last;
    } catch (e) {
      last = e;
    }
    await new Promise((r) => setTimeout(r, 25));
  }
  throw new Error('timed out waiting for ' + what + '; last: ' + JSON.stringify(last));
}

// Minimal XMLHttpRequest on top of node:http, enough for the plugin.
class FakeXHR {
  open(method, url) {
    this.method = method;
    this.url = url;
    this.headers = {};
  }
  setRequestHeader(k, v) {
    this.headers[k] = v;
  }
  send(body) {
    // Like a browser: a string body goes with Content-Length, never chunked.
    if (body != null) this.headers['Content-Length'] = Buffer.byteLength(body);
    const req = http.request(this.url, { method: this.method, headers: this.headers }, (res) => {
      let data = '';
      res.setEncoding('utf8');
      res.on('data', (c) => (data += c));
      res.on('end', () => {
        this.status = res.statusCode;
        this.responseText = data;
        if (this.onload) this.onload();
      });
    });
    req.setTimeout(this.timeout || 0, () => {
      req.destroy();
      if (this.ontimeout) this.ontimeout();
    });
    req.on('error', () => this.onerror && this.onerror());
    req.on('socket', (s) => s.unref());
    if (body != null) req.write(body);
    req.end();
  }
}

function subscribe() {
  const handlers = {};
  return {
    follow(name, fn) {
      (handlers[name] = handlers[name] || []).push(fn);
    },
    send(name, data) {
      (handlers[name] || []).forEach((fn) => fn(data));
    },
  };
}

function fakeLampa() {
  const calls = [];
  const rec = (name) => (...args) => calls.push([name, ...args]);
  return {
    calls,
    Listener: subscribe(),
    Player: { listener: subscribe(), close: rec('Player.close') },
    PlayerVideo: {
      listener: subscribe(),
      play: rec('play'),
      pause: rec('pause'),
      playpause: rec('playpause'),
      to: rec('to'),
      rewind: rec('rewind'),
    },
    PlayerPlaylist: { listener: subscribe(), next: rec('next'), prev: rec('prev') },
    Noty: { show: rec('Noty.show') },
  };
}

before(async () => {
  server = spawn('python3', ['-I', SERVER, '--host', '127.0.0.1', '--port', '0'], { stdio: ['ignore', 'pipe', 'inherit'] });
  base = await new Promise((resolve, reject) => {
    let out = '';
    server.stdout.on('data', (c) => {
      out += c;
      const m = out.match(/Plugin URL for Lampa:\s+(http:\/\/\S+)\/plugin\.js/);
      if (m) resolve(m[1]);
    });
    server.on('exit', (code) => reject(new Error('server exited ' + code)));
  });
});

after(() => server && server.kill());

test('season and episode numbers from player titles', async () => {
  const plugin = await httpRequest('GET', base + '/plugin.js');
  const Lampa = fakeLampa();
  const sandbox = { Lampa, XMLHttpRequest: class { open() {} setRequestHeader() {} send() {} }, setTimeout: () => 0, clearTimeout() {}, console, appready: true };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(plugin.text, sandbox);
  const cases = {
    'S1 / Серия 2': [1, 2],
    'S12 / СЕРИЯ 10': [12, 10],
    '2 сезон 5 серия': [2, 5],
    'Сезон 3, Серия 7': [3, 7],
    'S01E05': [1, 5],
    'Дубляж': [null, null],
  };
  const got = {};
  for (const title of Object.keys(cases)) {
    let sent;
    sandbox.XMLHttpRequest = class { open() {} setRequestHeader() {} send(body) { sent = body; } };
    Lampa.Player.listener.send('start', { title });
    const s = JSON.parse(sent);
    got[title] = [s.season, s.episode];
  }
  assert.deepEqual(got, cases);
});

test('plugin and server: report state and run commands', async () => {
  const plugin = await httpRequest('GET', base + '/plugin.js');
  assert.equal(plugin.status, 200);
  assert.ok(plugin.text.includes(`'${base}'`), 'server fills in its own address');
  assert.ok(!plugin.text.includes('__LAMPA_REMOTE_BASE__'));

  const Lampa = fakeLampa();
  // unref: the plugin keeps retrying after the server stops; that must not keep the test process alive
  const unrefTimeout = (fn, ms) => {
    const t = setTimeout(fn, ms);
    t.unref();
    return t;
  };
  const sandbox = { Lampa, XMLHttpRequest: FakeXHR, setTimeout: unrefTimeout, clearTimeout, console, appready: false };
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(plugin.text, sandbox);

  // Nothing happens until Lampa says it is ready.
  assert.equal((await getJson('/now')).tv_connected, false);
  Lampa.Listener.send('app', { type: 'ready' });
  await waitFor(async () => (await getJson('/now')).tv_connected, 'plugin to connect');
  await waitFor(() => Lampa.calls.some((c) => c[0] === 'Noty.show'), 'connected notice');

  // Open a series card, then play episode 1 of 2.
  Lampa.Listener.send('full', { type: 'complite', data: { movie: { id: 7, name: 'Тестовый сериал', original_name: 'Test Show', first_air_date: '2024-03-01' } } });
  // Like Online Mod: start carries no playlist; the season's playlist arrives afterwards through
  // PlayerPlaylist 'set', its urls are lazy functions, and Lampa may not know the position.
  const lazy = () => {};
  const playlist = [{ url: lazy, title: 'S1 / Серия 1' }, { url: lazy, title: 'S1 / Серия 2' }];
  Lampa.Player.listener.send('start', { url: 'https://cdn/ep1.m3u8', title: 'S1 / Серия 1' });
  Lampa.PlayerPlaylist.listener.send('set', { playlist, position: -1 });
  Lampa.PlayerVideo.listener.send('play', {});
  Lampa.PlayerVideo.listener.send('timeupdate', { current: 10, duration: 100 });

  const now = await waitFor(async () => {
    const s = await getJson('/now');
    return s.active && s.playing && s.current === 10 ? s : null;
  }, 'playing state');
  assert.equal(now.display, 'Тестовый сериал — S1 / Серия 1');
  assert.deepEqual(now.card, { id: 7, title: 'Тестовый сериал', original_title: 'Test Show', year: 2024, type: 'tv', poster: null });
  assert.equal(now.season, 1);
  assert.equal(now.episode, 1);
  assert.equal(now.duration, 100);
  assert.equal(now.episode_index, 0, 'found by title');
  assert.equal(now.episodes, 2);
  assert.deepEqual(now.debug.events, { start: 1, playlist_set: 1, play: 1, timeupdate: 1 });

  // Commands reach the player.
  for (const cmd of [{ cmd: 'seek', value: 42 }, { cmd: 'playpause' }, { cmd: 'rewind', value: -30 }, { cmd: 'rewind', value: 15 }, { cmd: 'next' }]) {
    const r = await postJson('/cmd', cmd);
    assert.equal(r.ok, true, JSON.stringify(r));
  }
  await waitFor(() => Lampa.calls.some((c) => c[0] === 'next'), 'commands to arrive');
  const played = Lampa.calls.filter((c) => c[0] !== 'Noty.show');
  assert.deepEqual(played, [['to', 42], ['playpause'], ['rewind', false, 30], ['rewind', true, 15], ['next']]);

  // Next episode inside the player only fires playlist 'select'.
  Lampa.PlayerPlaylist.listener.send('select', { playlist, position: 1, item: playlist[1] });
  const ep2 = await waitFor(async () => {
    const s = await getJson('/now');
    return s.display === 'Тестовый сериал — S1 / Серия 2' ? s : null;
  }, 'episode 2');
  assert.equal(ep2.episode, 2);
  assert.equal(ep2.episode_index, 1);
  assert.equal(ep2.current, 0);

  Lampa.PlayerVideo.listener.send('pause', {});
  await waitFor(async () => (await getJson('/now')).playing === false, 'paused');

  // Closing the player clears the state, and commands are ignored while it is closed.
  Lampa.Player.listener.send('destroy', {});
  await waitFor(async () => (await getJson('/now')).active === false, 'player closed');
  const before = Lampa.calls.length;
  await postJson('/cmd', { cmd: 'play' });
  await new Promise((r) => setTimeout(r, 300));
  assert.equal(Lampa.calls.length, before, 'no player calls while closed');
});


// ---- UI commands: a server of its own per test, so no other plugin steals the commands ----

async function startServer() {
  const proc = spawn('python3', ['-I', SERVER, '--host', '127.0.0.1', '--port', '0'], { stdio: ['ignore', 'pipe', 'inherit'] });
  const url = await new Promise((resolve, reject) => {
    let out = '';
    proc.stdout.on('data', (c) => {
      out += c;
      const m = out.match(/Plugin URL for Lampa:\s+(http:\/\/\S+)\/plugin\.js/);
      if (m) resolve(m[1]);
    });
    proc.on('exit', (code) => reject(new Error('server exited ' + code)));
  });
  return { proc, url };
}

function fakeElement(text, rect = { top: 100, left: 100, width: 200, height: 50 }, focused = false) {
  const el = {
    textContent: text,
    events: [],
    focused,
    classList: { contains: (name) => name === 'focus' && el.focused },
    getBoundingClientRect: () => ({ ...rect, right: rect.left + rect.width, bottom: rect.top + rect.height }),
    querySelector: () => null,
    dispatchEvent(e) {
      el.events.push(e.type);
      if (e.type === 'hover:enter' && el.onEnter) el.onEnter();
    },
  };
  return el;
}

// An Online Mod list item: focus and the watched mark (.torrent-item__viewed) as Online Mod sets them.
// `onEnter` is what Online Mod does when the item is pressed.
function onlineItem(text, { focused = false, viewed = false, onEnter } = {}) {
  const el = fakeElement(text, undefined, focused);
  el.querySelector = (sel) => (sel === '.torrent-item__viewed' && viewed ? {} : null);
  el.onEnter = onEnter;
  return el;
}

// A plugin in a fake Lampa with a fake DOM, connected to its own server. `ctx.api` talks to that server.
// `focus`: what document.hasFocus() returns; left out, the document has no hasFocus at all.
// `listMs`: the plugin's wait for Online Mod's list, shortened for the test.
// ctx.online: Online Mod's list items (.selector.online); ctx.menu: the items of an open Lampa Select.
async function rig(elements, { controller = 'content', player = false, focus, visibility, listMs } = {}) {
  const { proc, url } = await startServer();
  const plugin = await httpRequest('GET', url + '/plugin.js');
  const Lampa = fakeLampa();
  // calls come from the plugin's vm realm: copy them so deepEqual compares plain objects
  const ctx = { Lampa, elements, controller, focus, visibility, online: [], menu: [], injected: [], get calls() { return JSON.parse(JSON.stringify(Lampa.calls)); } };
  const rec = (name) => (...args) => Lampa.calls.push([name, ...args]);
  Lampa.Search = { open: rec('Search.open') };
  Lampa.Activity = { push: rec('Activity.push'), active: () => ({ component: 'main', title: 'Главная' }) };
  Lampa.Controller = {
    move: rec('Controller.move'),
    enter: rec('Controller.enter'),
    back: rec('Controller.back'),
    focus: (el) => {
      Lampa.calls.push(['Controller.focus', elements.includes(el) ? elements.indexOf(el) : el.textContent]);
      for (const other of [...ctx.elements, ...ctx.online, ...ctx.menu]) other.focused = false;
      el.focused = true;
    },
    enabled: () => ({ name: ctx.controller }),
  };
  const document = {
    querySelectorAll: (sel) => ({ '.selector': ctx.elements, '.selector.online': ctx.online, '.selectbox-item': ctx.menu })[sel] || [],
    querySelector: () => null,
    createEvent: () => ({ initEvent(type) { this.type = type; } }),
  };
  if (focus !== undefined) document.hasFocus = () => ctx.focus;
  if (visibility !== undefined) Object.defineProperty(document, 'visibilityState', { get: () => ctx.visibility });
  const unrefTimeout = (fn, ms) => {
    const t = setTimeout(fn, ms);
    t.unref();
    return t;
  };
  // server.py gives every UI command an answer id; the bridge's shelf queues watch without one.
  // A command in ctx.injected is the answer to the plugin's next poll instead of the server's.
  class TapXHR extends FakeXHR {
    send(body) {
      if (this.method === 'GET' && this.url.includes('/poll?') && ctx.injected.length) {
        const commands = ctx.injected.splice(0);
        setTimeout(() => {
          this.status = 200;
          this.responseText = JSON.stringify({ commands });
          if (this.onload) this.onload();
        }, 0);
        return;
      }
      super.send(body);
    }
  }
  // window listeners, so the test can press a key on the remote (ctx.keydown)
  const listeners = [];
  const sandbox = {
    Lampa, document, innerWidth: 1920, innerHeight: 1080, XMLHttpRequest: TapXHR, setTimeout: unrefTimeout, clearTimeout, console, appready: true,
    addEventListener: (type, fn) => listeners.push([type, fn]),
    removeEventListener: (type, fn) => {
      const i = listeners.findIndex((l) => l[0] === type && l[1] === fn);
      if (i !== -1) listeners.splice(i, 1);
    },
  };
  ctx.keydown = () => listeners.filter((l) => l[0] === 'keydown').forEach((l) => l[1]({ type: 'keydown', keyCode: 40 }));
  if (listMs) sandbox.lampa_remote_watch_list_ms = listMs;
  sandbox.window = sandbox;
  vm.createContext(sandbox);
  vm.runInContext(plugin.text, sandbox);
  if (player) Lampa.Player.listener.send('start', { title: 'x' });
  const get = async (p) => JSON.parse((await httpRequest('GET', url + p)).text);
  const post = async (p, obj) => JSON.parse((await httpRequest('POST', url + p, JSON.stringify(obj), { 'Content-Type': 'application/json' })).text);
  await waitFor(async () => (await get('/now')).tv_connected, 'plugin to connect');
  // The server sees the first poll before the plugin has its answer; the notice (and the report
  // before it) come with that answer, so wait for them rather than let them land mid-test.
  await waitFor(() => Lampa.calls.some((c) => c[0] === 'Noty.show'), 'connected notice');
  // That report carries the state from before the test; let the server have it first, or it can
  // land after the test's own report and undo it.
  await waitFor(async () => (await get('/now')).updated_ago !== null, 'first report');
  Lampa.calls.length = 0; // drop the connected notice
  ctx.get = get;
  ctx.cmd = (obj) => post('/cmd', obj);
  // Hand the plugin a command with no answer id; a screen command wakes the poll that waits now,
  // and the plugin's next poll gets the injected command.
  ctx.inject = async (command) => {
    ctx.injected.push(command);
    await ctx.cmd({ cmd: 'screen' });
  };
  ctx.stop = () => proc.kill();
  return ctx;
}

const LONG = 'д'.repeat(120);
function screenElements() {
  return [
    fakeElement('  Интерстеллар\n (2014) '),
    fakeElement('Смотреть', undefined, true),
    fakeElement('скрытый', { top: 0, left: 0, width: 0, height: 0 }),
    fakeElement('за краем', { top: 2000, left: 100, width: 200, height: 50 }),
    fakeElement(LONG),
  ];
}

test('ui commands run in Lampa and answer with the screen', async () => {
  const r = await rig(screenElements());
  try {
    const res = await r.cmd({ cmd: 'search', query: 'Интерстеллар' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(r.calls, [['Search.open', { input: 'Интерстеллар' }]]);
    assert.deepEqual(res.screen.items, [
      { i: 0, text: 'Интерстеллар (2014)', focused: false },
      { i: 1, text: 'Смотреть', focused: true },
      { i: 2, text: 'д'.repeat(80), focused: false },
    ]);
    assert.equal(res.screen.focused, 'Смотреть');
    assert.equal(res.screen.player, false);
    assert.equal(res.screen.settings, false);
    assert.equal(res.screen.activity, 'main');
    assert.equal(res.screen.title, 'Главная');
    assert.equal(res.screen.controller, 'content');
    const again = await r.cmd({ cmd: 'screen' });
    assert.equal(again.ok, true);
    assert.equal(again.screen.items.length, 3);
  } finally {
    r.stop();
  }
});

test('screen caps items and reports the player', async () => {
  const many = [];
  for (let i = 0; i < 70; i++) many.push(fakeElement('item ' + i));
  const r = await rig(many, { player: true });
  try {
    const res = await r.cmd({ cmd: 'screen' });
    assert.equal(res.screen.items.length, 50);
    assert.equal(res.screen.items[49].text, 'item 49');
    assert.equal(res.screen.player, true);
  } finally {
    r.stop();
  }
});

// On the stick a bare {id, source} card hangs Lampa's card screen on a spinner: the plugin fetches
// the full card first and pushes it the way Lampa's own lists do.
test('open_card fetches the full card and pushes full with it', async () => {
  const r = await rig([]);
  try {
    const card = { id: 1447, name: 'Ясновидец', original_name: 'Psych', first_air_date: '2006-07-07', number_of_seasons: 8, source: 'tmdb' };
    r.Lampa.Api = { full(params, onComplete) { r.Lampa.calls.push(['Api.full', params]); setTimeout(() => onComplete({ movie: card, persons: {} }), 10); } };
    let res = await r.cmd({ cmd: 'open_card', id: 1447, type: 'tv' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.ok(res.screen);
    assert.deepEqual(r.calls, [
      ['Api.full', { id: 1447, method: 'tv', source: 'tmdb', card: { id: 1447, source: 'tmdb' } }],
      ['Activity.push', { url: '', component: 'full', id: 1447, method: 'tv', card, source: 'tmdb' }],
    ]);

    // Api.full fails: the TMDB record through Lampa's own TMDB access.
    r.Lampa.calls.length = 0;
    let url = null;
    r.Lampa.Api = { full(params, onComplete, onError) { onError('boom'); } };
    r.Lampa.TMDB = { api: (u) => 'https://tmdb.test/3/' + u, key: () => 'KEY' };
    r.Lampa.Reguest = function () {
      this.silent = (u, onComplete) => { url = u; onComplete({ id: 603, title: 'Матрица', original_title: 'The Matrix', release_date: '1999-03-30' }); };
    };
    res = await r.cmd({ cmd: 'open_card', id: 603, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.match(url, /^https:\/\/tmdb\.test\/3\/movie\/603\?language=ru&api_key=KEY$/);
    const raw = { id: 603, title: 'Матрица', original_title: 'The Matrix', release_date: '1999-03-30', source: 'tmdb' };
    assert.deepEqual(r.calls, [['Activity.push', { url: '', component: 'full', id: 603, method: 'movie', card: raw, source: 'tmdb' }]]);

    // No card at all: an error, and no card screen that would hang.
    r.Lampa.calls.length = 0;
    r.Lampa.Reguest = function () { this.silent = (u, onComplete, onError) => onError('TMDB down'); };
    res = await r.cmd({ cmd: 'open_card', id: 603, type: 'movie' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'TMDB down');
    assert.deepEqual(r.calls, []);
  } finally {
    r.stop();
  }
});

function tmdbResults(n) {
  const out = [{ id: 603, media_type: 'movie', title: 'Матрица', original_title: 'The Matrix', release_date: '1999-03-30' },
    { id: 1396, media_type: 'tv', name: 'Во все тяжкие', original_name: 'Breaking Bad', first_air_date: '2008-01-20' },
    { id: 287, media_type: 'person', name: 'Somebody' }];
  for (let i = 0; i < n; i++) out.push({ id: 1000 + i, media_type: 'movie', title: 'M' + i, original_title: 'M' + i, release_date: '' });
  return out;
}

test('find returns candidates', async () => {
  const r = await rig([]);
  try {
    const queries = [];
    r.Lampa.Api = { sources: { tmdb: { search(params, onComplete) { queries.push(params); onComplete({ results: tmdbResults(20) }); } } } };
    const res = await r.cmd({ cmd: 'find', query: 'Матрица' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(queries[0].query, 'Матрица');
    assert.equal(res.data.items.length, 10);
    assert.deepEqual(res.data.items[0], { id: 603, type: 'movie', title: 'Матрица', original_title: 'The Matrix', year: 1999 });
    assert.deepEqual(res.data.items[1], { id: 1396, type: 'tv', title: 'Во все тяжкие', original_title: 'Breaking Bad', year: 2008 });
    assert.equal(res.data.items[2].id, 1000, 'people are skipped');
    assert.equal(res.data.items[2].year, null);
    assert.ok(res.screen);
  } finally {
    r.stop();
  }
});

test('find falls back to TMDB.api, then Api.search', async () => {
  let r = await rig([]);
  try {
    let url = null;
    r.Lampa.TMDB = { api: (u) => 'https://tmdb.test/3/' + u };
    r.Lampa.Reguest = function () {
      this.silent = (u, onComplete) => { url = u; onComplete({ results: tmdbResults(0) }); };
    };
    const res = await r.cmd({ cmd: 'find', query: 'a b&c' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.match(url, /^https:\/\/tmdb\.test\/3\/search\/multi\?/);
    assert.match(url, /query=a%20b%26c/);
    assert.deepEqual(res.data.items.map((i) => i.id), [603, 1396]);
  } finally {
    r.stop();
  }
  r = await rig([]);
  try {
    r.Lampa.Api = { search(params, onComplete) { onComplete([{ title: 'Фильмы', results: [{ id: 1, title: 'F', release_date: '2001-01-01' }] }, { title: 'Сериалы', results: [{ id: 2, name: 'S', first_air_date: '2002-02-02' }] }]); } };
    const res = await r.cmd({ cmd: 'find', query: 'x' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(res.data.items.map((i) => [i.id, i.type, i.year]), [[1, 'movie', 2001], [2, 'tv', 2002]]);
  } finally {
    r.stop();
  }
});

test('find drops person groups and keeps series next to movies', async () => {
  const r = await rig([]);
  try {
    const movies = [];
    for (let i = 0; i < 10; i++) movies.push({ id: 100 + i, title: 'M' + i, release_date: '2000-01-01' });
    const tv = [1, 2, 3].map((i) => ({ id: 200 + i, name: 'S' + i, first_air_date: '2010-01-01' }));
    const people = [{ id: 300, name: 'Person' }];
    r.Lampa.Api = { sources: { tmdb: { search(params, onComplete) {
      onComplete([{ type: 'movie', results: movies }, { type: 'person', results: people }, { type: 'tv', results: tv }]);
    } } } };
    const res = await r.cmd({ cmd: 'find', query: 'x' });
    assert.equal(res.ok, true, JSON.stringify(res));
    const ids = res.data.items.map((i) => i.id);
    assert.equal(ids.length, 10);
    assert.ok(!ids.includes(300), 'no people');
    assert.deepEqual(ids.slice(0, 4), [100, 201, 101, 202], 'round-robin keeps each group\'s order');
    assert.ok([201, 202, 203].every((id) => ids.includes(id)), 'all series present');
    assert.equal(res.data.items.find((i) => i.id === 201).type, 'tv');
    assert.equal(res.data.items[0].type, 'movie');
  } finally {
    r.stop();
  }
});

test('find with nothing found answers ok with no items', async () => {
  const r = await rig([]);
  try {
    r.Lampa.Api = { sources: { tmdb: { search(params, onComplete) { onComplete({ results: [] }); } } } };
    let res = await r.cmd({ cmd: 'find', query: 'zzz' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(res.data, { items: [] });
    r.Lampa.Api = { sources: { tmdb: { search(params, onComplete, onError) { onError('boom'); } } } };
    res = await r.cmd({ cmd: 'find', query: 'zzz' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'boom');
  } finally {
    r.stop();
  }
});

test('open history uses historyActivity', async () => {
  const r = await rig([]);
  try {
    const activity = { url: '', title: 'История', component: 'favorite', type: 'history', page: 1 };
    r.Lampa.Favorite = { historyActivity() { r.Lampa.calls.push(['historyActivity']); return activity; } };
    const res = await r.cmd({ cmd: 'open', section: 'history' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(r.calls, [['historyActivity'], ['Activity.push', activity]]);
  } finally {
    r.stop();
  }
});

test('open pushes the sections Lampa\'s menu opens', async () => {
  const r = await rig([]);
  try {
    const want = {
      history: { url: '', title: 'История', component: 'favorite', type: 'history' },
      bookmarks: { url: '', title: 'Закладки', component: 'favorite', type: 'book' },
      likes: { url: '', title: 'Понравилось', component: 'favorite', type: 'like' },
      later: { url: '', title: 'Позже', component: 'favorite', type: 'wath' },
      main: { url: '', title: 'Главная', component: 'main', source: 'tmdb' },
      movies: { url: 'movie', title: 'Фильмы', component: 'category', source: 'tmdb' },
      series: { url: 'tv', title: 'Сериалы', component: 'category', source: 'tmdb' },
    };
    for (const section of Object.keys(want)) {
      r.Lampa.calls.length = 0;
      const res = await r.cmd({ cmd: 'open', section });
      assert.equal(res.ok, true, section + JSON.stringify(res));
      assert.deepEqual(r.calls, [['Activity.push', want[section]]], section);
    }
  } finally {
    r.stop();
  }
});

test('open bookmarks pushes favorite book', async () => {
  const r = await rig([]);
  try {
    const res = await r.cmd({ cmd: 'open', section: 'bookmarks' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(r.calls[0][0], 'Activity.push');
    assert.equal(r.calls[0][1].component, 'favorite');
    assert.equal(r.calls[0][1].type, 'book');
  } finally {
    r.stop();
  }
});

test('open is refused while settings are open', async () => {
  const r = await rig([], { controller: 'settings' });
  try {
    const res = await r.cmd({ cmd: 'open', section: 'history' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'settings');
    assert.equal(res.screen.settings, true);
    assert.deepEqual(r.calls, []);
  } finally {
    r.stop();
  }
});

// find changes nothing on screen, so the settings guard does not apply to it
test('find answers while settings are open', async () => {
  const r = await rig([], { controller: 'settings' });
  try {
    r.Lampa.Api = { sources: { tmdb: { search(params, onComplete) { r.Lampa.calls.push(['search']); onComplete({ results: [] }); } } } };
    const res = await r.cmd({ cmd: 'find', query: 'x' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(r.calls, [['search']]);
  } finally {
    r.stop();
  }
});

test('nav moves, enters and goes back', async () => {
  const r = await rig([]);
  try {
    for (const dir of ['up', 'enter', 'back']) assert.equal((await r.cmd({ cmd: 'nav', dir })).ok, true);
    assert.deepEqual(r.calls, [['Controller.move', 'up'], ['Controller.enter'], ['Controller.back']]);
  } finally {
    r.stop();
  }
});

test('select by text and by index', async () => {
  const els = [fakeElement('Интерстеллар (2014)'), fakeElement('Интерстеллар: наука'), fakeElement('Смотреть')];
  const r = await rig(els);
  try {
    let res = await r.cmd({ cmd: 'select', text: 'интерстеллар (2014)' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(r.calls, [['Controller.focus', 0]]);
    assert.deepEqual(els[0].events, ['hover:enter']);

    res = await r.cmd({ cmd: 'select', text: 'смотр' });
    assert.equal(res.ok, true);
    assert.deepEqual(els[2].events, ['hover:enter']);

    res = await r.cmd({ cmd: 'select', text: 'интерстеллар' }); // no exact match: first occurrence
    assert.equal(res.ok, true);
    assert.deepEqual(els[0].events, ['hover:enter', 'hover:enter']);

    res = await r.cmd({ cmd: 'select', index: 1 });
    assert.equal(res.ok, true);
    assert.deepEqual(els[1].events, ['hover:enter']);

    for (const body of [{ text: 'нет такого' }, { index: 99 }]) {
      res = await r.cmd({ cmd: 'select', ...body });
      assert.equal(res.ok, false);
      assert.equal(res.error, 'not found');
      assert.equal(res.screen.items.length, 3);
    }
  } finally {
    r.stop();
  }
});

test('nav and select are refused while settings are open', async () => {
  const els = [fakeElement('Пункт')];
  const r = await rig(els, { controller: 'settings' });
  try {
    for (const body of [{ cmd: 'nav', dir: 'down' }, { cmd: 'select', index: 0 }]) {
      const res = await r.cmd(body);
      assert.equal(res.ok, false);
      assert.equal(res.error, 'settings');
      assert.equal(res.screen.settings, true);
    }
    assert.deepEqual(r.calls, []);
    assert.deepEqual(els[0].events, []);
    const back = await r.cmd({ cmd: 'nav', dir: 'back' });
    assert.equal(back.ok, true);
    assert.deepEqual(r.calls, [['Controller.back']]);
  } finally {
    r.stop();
  }
});

test('a failing Lampa call is reported with the exception text', async () => {
  const r = await rig([]);
  try {
    r.Lampa.Search.open = () => {
      throw new Error('boom');
    };
    const res = await r.cmd({ cmd: 'search', query: 'x' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'boom');
    assert.ok(res.screen);
  } finally {
    r.stop();
  }
});

test('settings flag reaches /now', async () => {
  const r = await rig([], { controller: 'settings' });
  try {
    await waitFor(async () => (await r.get('/now')).settings === true, 'settings flag', 3000);
    r.controller = 'content';
    await waitFor(async () => (await r.get('/now')).settings === false, 'settings flag off', 3000);
  } finally {
    r.stop();
  }
});

// Long Back opens the native menu of Lampa's Android shell (change Lampa's address, backup and
// restore...) over the page: the page loses focus, and that counts as settings.
test('a page without focus reports settings', async () => {
  const r = await rig([], { focus: false });
  try {
    await waitFor(async () => (await r.get('/now')).settings === true, 'settings flag without focus', 3000);
    const res = await r.cmd({ cmd: 'nav', dir: 'down' });
    assert.equal(res.error, 'settings');
    assert.equal(res.screen.settings, true);
    r.focus = true;
    await waitFor(async () => (await r.get('/now')).settings === false, 'settings flag with focus back', 3000);
  } finally {
    r.stop();
  }
});

// A backgrounded Lampa has no focus either; that is not settings.
test('a hidden page without focus does not report settings', async () => {
  const r = await rig([], { focus: false, visibility: 'hidden' });
  try {
    await new Promise((res) => setTimeout(res, 1500));
    assert.notEqual((await r.get('/now')).settings, true);
    r.visibility = 'visible';
    await waitFor(async () => (await r.get('/now')).settings === true, 'settings flag once visible', 3000);
  } finally {
    r.stop();
  }
});

test('a visible page without focus reports settings', async () => {
  const r = await rig([], { focus: false, visibility: 'visible' });
  try {
    await waitFor(async () => (await r.get('/now')).settings === true, 'settings flag, visible and unfocused', 3000);
  } finally {
    r.stop();
  }
});

test('card poster is reported', async () => {
  const r = await rig([]);
  try {
    r.Lampa.Listener.send('full', { type: 'complite', data: { movie: { id: 1, title: 'A', poster_path: '/abc.jpg' } } });
    r.Lampa.Player.listener.send('start', { title: 'x' });
    const now = await waitFor(async () => {
      const s = await r.get('/now');
      return s.card ? s : null;
    }, 'card');
    assert.ok(now.card.poster.endsWith('/abc.jpg'), now.card.poster);
    r.Lampa.Listener.send('full', { type: 'complite', data: { movie: { id: 2, title: 'B' } } });
    r.Lampa.Player.listener.send('start', { title: 'y' });
    await waitFor(async () => (await r.get('/now')).card?.id === 2, 'second card');
    assert.equal((await r.get('/now')).card.poster, null);
  } finally {
    r.stop();
  }
});


// ---- watch: play a title through Online Mod and pick up where it stopped ----

const sleep = (ms) => new Promise((res) => setTimeout(res, ms));
const MOVIE = { id: 157336, title: 'Интерстеллар', original_title: 'Interstellar', release_date: '2014-11-05', source: 'tmdb' };
const SHOW = { id: 1447, name: 'Ясновидец', original_title: 'Psych', original_name: 'Psych', first_air_date: '2006-07-07', number_of_seasons: 8, source: 'tmdb' };
// Item texts as Online Mod shows them on the stick (spike notes 2026-11-29).
const voice = (name, seen = '0 с. из 0 с. / 0%') => name + ' 360p ~ 1080p / Просмотрено - ' + seen;
const episode = (n, seen) => 'S1 / Серия ' + n + ' 360p ~ 1080p / Universal Russia / Просмотрено - ' + seen;

// A rig with Online Mod installed (or not): Api.full gives Lampa's full card, and each push of
// Online Mod's activity shows the next of `lists` (a function of the rig making the items) a moment later.
// Like Lampa, Activity.active() is the pushed object itself; r.activate(obj) moves to another screen.
async function watchRig(card, lists, { onlineMod = true, ...opts } = {}) {
  const r = await rig([], { listMs: 3000, ...opts });
  let current = { component: 'full', title: '' };
  let pushes = 0;
  r.Lampa.Component = { get: (name) => (onlineMod && name === 'online_mod' ? function OnlineMod() {} : undefined) };
  r.Lampa.Api = { full(params, onComplete) { r.Lampa.calls.push(['Api.full', params]); setTimeout(() => onComplete({ movie: card }), 10); } };
  r.Lampa.Activity.active = () => current;
  r.Lampa.Activity.push = (a) => {
    r.Lampa.calls.push(['Activity.push', a]);
    current = a;
    r.online = []; // a new screen: no list until Online Mod draws one
    const list = a.component === 'online_mod' ? lists[pushes++] : null;
    if (list) setTimeout(() => { r.online = list(r); }, 50);
  };
  r.activate = (a) => { current = a; };
  return r;
}

const pushed = (r) => r.calls.filter((c) => c[0] === 'Activity.push').map((c) => c[1].component);

test('watch plays the focused movie item', async () => {
  let items;
  const r = await watchRig(MOVIE, [() => (items = [
    onlineItem(voice('Дубляж')),
    onlineItem(voice('Многоголосый закадровый'), { focused: true }),
    onlineItem(voice('Студия Омикрон')),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(res.data, { title: 'Интерстеллар', item: voice('Многоголосый закадровый'), resume_s: null, timecode: null });
    assert.deepEqual(items.map((el) => el.events), [[], ['hover:enter'], []]);
    assert.deepEqual(r.calls.slice(0, 2), [
      ['Api.full', { id: 157336, method: 'movie', source: 'tmdb', card: { id: 157336, source: 'tmdb' } }],
      ['Activity.push', { url: '', title: 'Онлайн Мод', component: 'online_mod', search: 'Интерстеллар', search_one: 'Интерстеллар', search_two: 'Interstellar', movie: MOVIE, page: 1 }],
    ]);
    assert.ok(res.screen);
  } finally {
    r.stop();
  }
});

test('watch reports resume_s from the timeline', async () => {
  let items;
  const r = await watchRig(SHOW, [(rr) => (items = [
    onlineItem(episode(5, '42 м. из 43 м. / 98%'), { viewed: true }),
    // Lampa asks "start from 17:30?" (player_timecode 'ask') and goes on by itself after 8 s.
    onlineItem(episode(6, '17 м. из 43 м. / 41%'), { focused: true, viewed: true, onEnter: () => { rr.controller = 'select'; rr.menu = [onlineItem('Начать с 17:30?'), onlineItem('Начать сначала')]; } }),
    onlineItem(episode(7, '0 с. из 0 с. / 0%')),
  ])]);
  try {
    r.Lampa.Utils = { hash: (s) => 'h:' + s };
    r.Lampa.Timeline = { view: (hash) => (hash === 'h:16Psych' ? { percent: 41, time: 1050, duration: 2580 } : { percent: 0, time: 0, duration: 0 }) };
    r.Lampa.Storage = { field: (name) => (name === 'player_timecode' ? 'ask' : undefined) };
    const res = await r.cmd({ cmd: 'watch', id: 1447, type: 'tv' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(res.data, { title: 'Ясновидец', item: episode(6, '17 м. из 43 м. / 41%'), resume_s: 1050, timecode: 'ask' });
    assert.deepEqual(items.map((el) => el.events), [[], ['hover:enter'], []]);
    await sleep(800);
    assert.deepEqual(r.menu.map((el) => el.events), [[], []], 'Lampa\'s own question is left alone');
  } finally {
    r.stop();
  }
});

test('watch with timecode again reports no resume', async () => {
  let items;
  const r = await watchRig(MOVIE, [() => (items = [
    onlineItem(voice('Дубляж', '46 м. из 2 ч. 49 м. / 27%'), { focused: true, viewed: true }),
    onlineItem(voice('Сербин')),
  ])]);
  try {
    r.Lampa.Utils = { hash: (s) => 'h:' + s };
    r.Lampa.Timeline = { view: (hash) => (hash === 'h:Interstellar' ? { percent: 27, time: 2760, duration: 10140 } : { percent: 0, time: 0, duration: 0 }) };
    r.Lampa.Storage = { field: (name) => (name === 'player_timecode' ? 'again' : undefined) };
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(res.data, { title: 'Интерстеллар', item: voice('Дубляж', '46 м. из 2 ч. 49 м. / 27%'), resume_s: null, timecode: 'again' });
    assert.deepEqual(items.map((el) => el.events), [['hover:enter'], []]);
  } finally {
    r.stop();
  }
});

test('watch moves past a finished episode', async () => {
  let items;
  const r = await watchRig(SHOW, [() => (items = [
    onlineItem(episode(5, '42 м. из 43 м. / 98%'), { viewed: true }),
    onlineItem(episode(6, '41 м. из 43 м. / 95%'), { focused: true, viewed: true }),
    onlineItem(episode(7, '0 с. из 0 с. / 0%')),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 1447, type: 'tv' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(res.data.item, episode(7, '0 с. из 0 с. / 0%'));
    assert.equal(res.data.resume_s, null);
    assert.deepEqual(items.map((el) => el.events), [[], [], ['hover:enter']]);
  } finally {
    r.stop();
  }
});

test('watch stops at a finished season', async () => {
  let items;
  const r = await watchRig(SHOW, [() => (items = [
    onlineItem(episode(7, '42 м. из 43 м. / 98%'), { viewed: true }),
    onlineItem(episode(8, '43 м. из 43 м. / 99%'), { focused: true, viewed: true }),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 1447, type: 'tv' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'season_done');
    assert.deepEqual(items.map((el) => el.events), [[], []]);
    assert.ok(res.screen);
  } finally {
    r.stop();
  }
});

test('watch picks the similar that matches the card', async () => {
  let similars;
  let voices;
  const r = await watchRig(MOVIE, [(rr) => (similars = [
    onlineItem('Наука «Интерстеллар» 2014 / The Science of Interstellar', { focused: true }),
    onlineItem('Интерстеллар 2015 / Interstellar'),
    onlineItem('Интерстеллар 2014 / Interstellar', {
      onEnter: () => setTimeout(() => { rr.online = voices = [onlineItem(voice('Дубляж'), { focused: true }), onlineItem(voice('Сербин'))]; }, 100),
    }),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(res.data.item, voice('Дубляж'));
    assert.deepEqual(similars.map((el) => el.events), [[], [], ['hover:enter']]);
    assert.deepEqual(voices.map((el) => el.events), [['hover:enter'], []]);
  } finally {
    r.stop();
  }
});

test('watch refuses ambiguous similars', async () => {
  const lists = [
    // two match the card
    () => [onlineItem('Интерстеллар 2014 / Interstellar', { focused: true }), onlineItem('Interstellar 2014 / Интерстеллар')],
    // none of several does: never the first one blindly
    () => [onlineItem('Наука «Интерстеллар» 2014 / The Science of Interstellar', { focused: true }), onlineItem('Интерстеллар 2015 / Interstellar')],
  ];
  const shown = [];
  const r = await watchRig(MOVIE, lists.map((make) => () => { const items = make(); shown.push(items); return items; }));
  try {
    for (let i = 0; i < 2; i++) {
      const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
      assert.equal(res.ok, false, JSON.stringify(res));
      assert.equal(res.error, 'ambiguous_source');
    }
    assert.equal(shown.length, 2);
    assert.deepEqual(shown.flat().map((el) => el.events), [[], [], [], []]);
  } finally {
    r.stop();
  }
});

// HDrezka names a title several ways, the year attached to one of them (seen on the stick, TV 276161).
const LESSON = { id: 276161, name: 'Истинное образование', original_name: '참교육', first_air_date: '2026-01-02', number_of_seasons: 1, source: 'tmdb' };
const LESSON_SIMILAR = 'Пусть послужит вам уроком / Истинное образование 2026 / Chamgyoyuk / Teach You a Lesson';
const pressedThen = (rr, next) => () => setTimeout(() => { rr.online = next(); }, 100);

test('watch takes a lone multi-name similar', async () => {
  let similars;
  let episodes;
  const r = await watchRig(LESSON, [(rr) => (similars = [
    onlineItem(LESSON_SIMILAR, { focused: true, onEnter: pressedThen(rr, () => (episodes = [onlineItem(episode(1, '0 с. из 0 с. / 0%'), { focused: true })])) }),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 276161, type: 'tv' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(res.data.title, 'Истинное образование');
    assert.deepEqual(similars[0].events, ['hover:enter']);
    assert.deepEqual(episodes[0].events, ['hover:enter']);
  } finally {
    r.stop();
  }
});

test('watch picks the multi-name similar that has the card among its names', async () => {
  let similars;
  const r = await watchRig(LESSON, [(rr) => (similars = [
    onlineItem('Учитель на замену / Настоящий учитель 2026 / Chamseuseung / True Teacher', { focused: true }),
    onlineItem('Пусть послужит вам уроком / Истинное Образование 2026 / Chamgyoyuk / Teach You a Lesson', {
      onEnter: pressedThen(rr, () => [onlineItem(episode(1, '0 с. из 0 с. / 0%'), { focused: true })]),
    }),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 276161, type: 'tv' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.deepEqual(similars.map((el) => el.events), [[], ['hover:enter']]);
  } finally {
    r.stop();
  }
});

// The owner: a lone similar is pressed even when its names do not match; Online Mod searched for this card.
test('watch takes a lone similar that does not match', async () => {
  let similars;
  let voices;
  const r = await watchRig(MOVIE, [(rr) => (similars = [
    onlineItem('Наука «Интерстеллар» 2014 / The Science of Interstellar', { focused: true, onEnter: pressedThen(rr, () => (voices = [onlineItem(voice('Дубляж'), { focused: true })])) }),
  ])]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(res.data.item, voice('Дубляж'));
    assert.deepEqual(similars[0].events, ['hover:enter']);
    assert.deepEqual(voices[0].events, ['hover:enter']);
  } finally {
    r.stop();
  }
});

test('watch takes the first item of a voice menu', async () => {
  const r = await watchRig(MOVIE, [(rr) => [
    onlineItem('Интерстеллар 360p ~ 1080p / Просмотрено - 0 с. из 0 с. / 0%', { focused: true, onEnter: () => setTimeout(() => {
      rr.controller = 'select';
      rr.menu = [onlineItem('Дубляж'), onlineItem('Многоголосый закадровый')];
    }, 100) }),
  ]]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    await waitFor(() => r.menu.length && r.menu[0].events.length, 'menu item pressed', 3000);
    assert.deepEqual(r.menu.map((el) => el.events), [['hover:enter'], []]);
  } finally {
    r.stop();
  }
});

test('watch without online_mod', async () => {
  const r = await watchRig(MOVIE, [], { onlineMod: false });
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'no_online_mod');
    assert.deepEqual(r.calls, []);
  } finally {
    r.stop();
  }
});

test('watch times out without sources', async () => {
  const r = await watchRig(MOVIE, [null], { listMs: 600 });
  try {
    const started = Date.now();
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'no_sources');
    assert.ok(Date.now() - started >= 600);
    assert.deepEqual(pushed(r), ['online_mod']);
  } finally {
    r.stop();
  }
});

test('watch without an id falls back to the card', async () => {
  const r = await watchRig(SHOW, [], { onlineMod: false });
  try {
    await r.inject({ cmd: 'watch', card: 1447, type: 'tv' });
    await waitFor(() => pushed(r).length, 'card to open');
    assert.deepEqual(r.calls, [
      ['Api.full', { id: 1447, method: 'tv', source: 'tmdb', card: { id: 1447, source: 'tmdb' } }],
      ['Activity.push', { url: '', component: 'full', id: 1447, method: 'tv', card: SHOW, source: 'tmdb' }],
    ]);
  } finally {
    r.stop();
  }
});

test('watch answers once when pressing the matched similar throws', async () => {
  const r = await watchRig(MOVIE, [(rr) => [
    onlineItem('Интерстеллар 2014 / Interstellar', {
      focused: true,
      onEnter: () => setTimeout(() => { rr.online = [onlineItem(voice('Дубляж'), { focused: true })]; }, 50),
    }),
  ]]);
  try {
    const focus = r.Lampa.Controller.focus;
    r.Lampa.Controller.focus = (el) => {
      if (/Дубляж/.test(el.textContent)) throw new Error('boom');
      return focus(el);
    };
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, false, JSON.stringify(res));
    assert.match(res.error, /boom/);
  } finally {
    r.stop();
  }
});

// The bridge's translucent trampoline can sit over Lampa for a moment: a shelf watch (no answer id)
// looks again before giving up silently.
test('a shelf watch waits out a short loss of focus', async () => {
  const r = await watchRig(MOVIE, [() => [onlineItem(voice('Дубляж'), { focused: true })]], { focus: false });
  try {
    await r.inject({ cmd: 'watch', card: 157336, type: 'movie' });
    await sleep(500);
    assert.deepEqual(r.calls, []); // still blocked
    r.focus = true;
    await waitFor(() => pushed(r).includes('online_mod'), 'the watch to run once focus is back', 3000);
  } finally {
    r.stop();
  }
});

test('watch refuses while settings are open', async () => {
  const r = await watchRig(MOVIE, [() => [onlineItem(voice('Дубляж'), { focused: true })]], { controller: 'settings' });
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, false);
    assert.equal(res.error, 'settings');
    assert.equal(res.screen.settings, true);
    assert.deepEqual(r.calls, []);
  } finally {
    r.stop();
  }
});

test('play still resumes the player', async () => {
  const r = await watchRig(MOVIE, [], { player: true });
  try {
    const res = await r.cmd({ cmd: 'play' });
    assert.equal(res.ok, true, JSON.stringify(res));
    await waitFor(() => r.calls.some((c) => c[0] === 'play'), 'player to resume');
    assert.deepEqual(r.calls, [['play']]);
  } finally {
    r.stop();
  }
});

// After the press only Online Mod's own menu on the screen that was pressed is answered; Online Mod's
// "Балансер" header and the card's "Смотреть" are Lampa Selects too, opened by the owner.
test('watch leaves alone the menus the owner opens', async () => {
  const owner = {
    'back on the card': (rr) => rr.activate({ component: 'full', title: 'Интерстеллар' }),
    'focus moved to the header': (rr) => { rr.online[0].focused = false; },
    'a key pressed': (rr) => rr.keydown(),
  };
  const later = (ms, fn) => setTimeout(fn, ms);
  const menus = [];
  const lists = Object.values(owner).map((act) => (rr) => [
    onlineItem(voice('Дубляж'), { focused: true, onEnter: () => later(100, () => {
      act(rr);
      later(300, () => {
        rr.controller = 'select';
        rr.menu = [onlineItem('Торренты'), onlineItem('Онлайн online_mod 25.10.2026')];
        menus.push(rr.menu);
      });
    }) }),
  ]);
  const r = await watchRig(MOVIE, lists);
  try {
    for (const what of Object.keys(owner)) {
      r.controller = 'content';
      r.menu = [];
      const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
      assert.equal(res.ok, true, what + JSON.stringify(res));
      await sleep(800);
      assert.equal(menus.length, Object.keys(owner).indexOf(what) + 1, what + ': the menu opened');
      assert.deepEqual(menus.at(-1).map((el) => el.events), [[], []], what);
    }
  } finally {
    r.stop();
  }
});

test('watch closes the player first', async () => {
  let items;
  const r = await watchRig(MOVIE, [() => (items = [onlineItem(voice('Дубляж'), { focused: true })])], { player: true });
  try {
    r.Lampa.Player.close = () => {
      r.Lampa.calls.push(['Player.close']);
      r.Lampa.Player.listener.send('destroy', {});
    };
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    const steps = r.calls.filter((c) => c[0] !== 'Controller.focus').map((c) => (c[0] === 'Activity.push' ? 'push ' + c[1].component : c[0]));
    assert.deepEqual(steps, ['Api.full', 'Player.close', 'push online_mod']);
    assert.deepEqual(items[0].events, ['hover:enter']);
  } finally {
    r.stop();
  }
});

test('watch normalizes a TV card with only name/original_name', async () => {
  let items;
  const BARE = { id: 1447, name: 'Ясновидец', original_name: 'Psych', first_air_date: '2006-07-07', number_of_seasons: 8, source: 'tmdb' };
  const r = await watchRig(BARE, [() => (items = [
    onlineItem(episode(6, '17 м. из 43 м. / 41%'), { focused: true, viewed: true }),
  ])]);
  try {
    r.Lampa.Utils = { hash: (s) => 'h:' + s };
    r.Lampa.Timeline = { view: (hash) => (hash === 'h:16Psych' ? { percent: 41, time: 1050, duration: 2580 } : { percent: 0, time: 0, duration: 0 }) };
    const res = await r.cmd({ cmd: 'watch', id: 1447, type: 'tv' });
    assert.equal(res.ok, true, JSON.stringify(res));
    const push = r.calls.find((c) => c[0] === 'Activity.push')[1];
    assert.equal(push.search, 'Ясновидец');
    assert.equal(push.search_one, 'Ясновидец');
    assert.equal(push.search_two, 'Psych');
    assert.equal(push.movie.release_date, '2006-07-07');
    assert.equal(res.data.resume_s, 1050, 'the hash is built from the original name');
  } finally {
    r.stop();
  }
});

test('watch reports resume_s when the printed percent rounds to 0', async () => {
  const r = await watchRig(MOVIE, [() => [
    onlineItem(voice('Дубляж', '46 с. из 2 ч. 49 м. / 0%'), { focused: true, viewed: true }),
  ]]);
  try {
    r.Lampa.Utils = { hash: (s) => 'h:' + s };
    r.Lampa.Timeline = { view: (hash) => (hash === 'h:Interstellar' ? { percent: 0.45, time: 46, duration: 10140 } : { percent: 0, time: 0, duration: 0 }) };
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    assert.equal(res.data.resume_s, 46);
  } finally {
    r.stop();
  }
});

test('watch falls back to the printed seconds without a timeline', async () => {
  const r = await watchRig(MOVIE, [() => [
    onlineItem(voice('Дубляж', '46 с. из 2 ч. 49 м. / 0%'), { focused: true, viewed: true }),
  ]]);
  try {
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.data.resume_s, 46);
  } finally {
    r.stop();
  }
});

test('watch makes its card the one a later player start reports', async () => {
  const A = { id: 1, title: 'Other Film', original_title: 'Other', release_date: '2001-01-01' };
  const r = await watchRig(MOVIE, [() => [onlineItem(voice('Дубляж'), { focused: true })]]);
  try {
    r.Lampa.Listener.send('full', { type: 'complite', data: { movie: A } });
    const res = await r.cmd({ cmd: 'watch', id: 157336, type: 'movie' });
    assert.equal(res.ok, true, JSON.stringify(res));
    r.Lampa.Player.listener.send('start', { title: 'S1 / Серия 7' });
    const now = await waitFor(async () => {
      const s = await r.get('/now');
      return s.card ? s : null;
    }, 'card');
    assert.equal(now.card.id, 157336);
    assert.equal(now.card.title, 'Интерстеллар');
  } finally {
    r.stop();
  }
});
