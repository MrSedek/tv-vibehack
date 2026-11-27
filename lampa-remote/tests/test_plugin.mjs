// End-to-end test: the real server.py plus plugin.js running in a fake Lampa.
// Run: node --test lampa-remote/tests/test_plugin.mjs
// LAMPA_REMOTE_URL=http://127.0.0.1:8765 runs it against a server that is already up instead
// (the TV bridge's Java server speaks the same protocol).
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
  if (process.env.LAMPA_REMOTE_URL) {
    base = process.env.LAMPA_REMOTE_URL.replace(/\/$/, '');
    return;
  }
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
  assert.deepEqual(now.card, { id: 7, title: 'Тестовый сериал', original_title: 'Test Show', year: 2024, type: 'tv' });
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
