// Uses Node's built-in runner only; nothing is installed or bundled in the APK.
const { readFileSync } = require('node:fs');
const { resolve } = require('node:path');
const test = require('node:test');
const assert = require('node:assert/strict');
const source = readFileSync(resolve(__dirname, '../app/src/main/java/app/cleartube/PlayerActivity.java'), 'utf8');
const script = source.match(/PLAYER_SCRIPT = """\n([\s\S]*?)\n\s*""";/)[1];
const run = new Function('document', 'window', 'mode', 'theater', 'action', 'amount', script);

function fixture() {
  const video = {
    controls: true, paused: false, ended: false, currentTime: 30, duration: 120,
    seekable: { length: 1, start: () => 0, end: () => 120 },
    pause() { this.paused = true; },
    play() { this.paused = false; return Promise.resolve(); }
  };
  const window = {};
  const document = {
    querySelector: () => video, getElementById: () => null,
    createElement: () => ({ isConnected: false, textContent: '', remove() { this.isConnected = false; } }),
    head: { appendChild(style) { style.isConnected = true; } }
  };
  return { video, window, document, call: (action = 'read', amount = 0, mode = true) => run(document, window, mode, true, action, amount) };
}

test('reads playback state and hides site controls in fullscreen', () => {
  const f = fixture();
  assert.deepEqual(f.call(), { available: true, paused: false, position: 30, duration: 120, seekable: true });
  assert.equal(f.video.controls, false);
  assert.match(f.window.__cleartubeNativePlayer.style.textContent, /100vw/);
});
test('toggles pause and resume', () => {
  const f = fixture();
  assert.equal(f.call('toggle').paused, true);
  assert.equal(f.call('toggle').paused, false);
});
test('seeks ten seconds in either direction and clamps endpoints', () => {
  const f = fixture();
  assert.equal(f.call('skip', -10).position, 20);
  assert.equal(f.call('skip', 10).position, 30);
  assert.equal(f.call('seek', 999).position, 120);
  assert.equal(f.call('seek', -100).position, 0);
});
test('respects discontinuous seekable ranges', () => {
  const f = fixture();
  f.video.seekable = { length: 2, start: i => i ? 90 : 0, end: i => i ? 120 : 40 };
  assert.equal(f.call('seek', 80).position, 90);
});
test('restores original website controls on fullscreen exit', () => {
  const f = fixture();
  f.call(); f.call('read', 0, false);
  assert.equal(f.video.controls, true);
  assert.equal(f.window.__cleartubeNativePlayer, undefined);
});
test('live or unknown duration disables seeking without blocking play', () => {
  const f = fixture(); f.video.duration = Infinity;
  assert.equal(f.call('skip', 10).position, 30);
  assert.equal(f.call().seekable, false);
  assert.equal(f.call('toggle').paused, true);
});
test('missing video reports unavailable', () => {
  const f = fixture(); f.document.querySelector = () => null;
  assert.deepEqual(f.call(), { available: false });
});
test('YouTube player API fallback supports playback and seek', () => {
  const f = fixture(); f.document.querySelector = () => null;
  let state = 1, position = 30;
  f.document.getElementById = () => ({
    getPlayerState: () => state, getDuration: () => 120, getCurrentTime: () => position,
    playVideo: () => { state = 1; }, pauseVideo: () => { state = 2; }, seekTo: n => { position = n; }
  });
  assert.equal(f.call('toggle').paused, true);
  assert.equal(f.call('toggle').paused, false);
  assert.equal(f.call('skip', 10).position, 40);
});
