// Offline state-machine fixtures for the optional desktop layout hook.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { test } = require('node:test');

const source = fs.readFileSync(path.join(__dirname, '../runtime/guest/foldable-layout.js'), 'utf8');
const preferenceKey = 'codex.android.foldable.sidebar.v1';
const layout = { foldable: true, insets: { left: 80, bottom: 64 } };

function fixture({ width = 1200, expanded = true, href = 'app://-/index.html', child = false } = {}) {
  const attributes = new Map();
  const styles = new Map();
  const storage = new Map();
  const frames = new Map();
  const sheets = [];
  const observers = new Set();
  let frameId = 0;
  let trigger;
  const media = new EventTarget();
  media.matches = width <= 950;
  const window = new EventTarget();
  Object.assign(window, { innerWidth: width, innerHeight: 1500, devicePixelRatio: 2,
    matchMedia: () => media });
  window.top = child ? {} : window;
  function makeButton(open) {
    const values = new Map([['aria-expanded', String(open)]]);
    return {
      isConnected: true,
      disabled: false,
      getClientRects: () => [{}],
      closest: () => null,
      getAttribute: name => values.get(name),
      click() {
        values.set('aria-expanded', String(values.get('aria-expanded') !== 'true'));
        for (const observer of observers) observer.callback([{ attributeName: 'aria-expanded', target: this }]);
      },
    };
  }
  trigger = makeButton(expanded);
  const document = {
    documentElement: {
      setAttribute: (name, value) => attributes.set(name, value),
      removeAttribute: name => attributes.delete(name),
      style: { setProperty: (name, value) => styles.set(name, value),
        removeProperty: name => styles.delete(name) },
    },
    head: { append: element => { element.isConnected = true; } },
    createElement() {
      const sheet = { isConnected: false, remove() { this.isConnected = false; } };
      sheets.push(sheet);
      return sheet;
    },
    querySelectorAll: () => trigger ? [trigger] : [],
  };
  const context = vm.createContext({
    window, document, location: { href }, AbortController,
    localStorage: { getItem: key => storage.get(key) ?? null,
      setItem: (key, value) => storage.set(key, value) },
    requestAnimationFrame: callback => { frames.set(++frameId, callback); return frameId; },
    cancelAnimationFrame: ident => frames.delete(ident),
    MutationObserver: class {
      constructor(callback) { this.callback = callback; }
      observe() { observers.add(this); }
      disconnect() { observers.delete(this); }
    },
  });
  vm.runInContext(source, context);
  function flush() {
    for (let attempt = 0; frames.size && attempt < 10; attempt++) {
      const pending = [...frames.values()];
      frames.clear();
      for (const callback of pending) callback();
    }
    assert.equal(frames.size, 0, 'layout settles without a frame loop');
  }
  return {
    context, attributes, styles, storage, sheets, flush,
    get button() { return trigger; },
    get hook() { return context.__codexFoldableLayout; },
    resize(next) {
      window.innerWidth = next;
      const changed = media.matches !== (next <= 950);
      media.matches = next <= 950;
      if (changed) media.dispatchEvent(new Event('change'));
      window.dispatchEvent(new Event('resize'));
      flush();
    },
    replaceButton(open) {
      trigger.isConnected = false;
      trigger = makeButton(open);
      for (const observer of observers) observer.callback([{ type: 'childList' }]);
      flush();
    },
  };
}

test('ordinary devices and external frames have no active layout', () => {
  const ordinary = fixture();
  ordinary.hook.update({ foldable: false });
  ordinary.resize(700);
  assert.equal(ordinary.attributes.size, 0);
  assert.equal(ordinary.sheets.some(sheet => sheet.isConnected), false);
  assert.equal(ordinary.button.getAttribute('aria-expanded'), 'true');
  assert.equal(fixture({ href: 'https://example.test/' }).hook, undefined);
  assert.equal(fixture({ child: true }).hook, undefined);
});

test('each available width keeps its sidebar choice through folding and rerender', () => {
  const phone = fixture({ width: 700 });
  phone.hook.update(layout);
  phone.flush();
  assert.equal(phone.button.getAttribute('aria-expanded'), 'false', 'cover starts collapsed');
  phone.button.click();
  phone.resize(1200);
  assert.equal(phone.button.getAttribute('aria-expanded'), 'true', 'wide choice preserved');
  phone.button.click();
  phone.resize(700);
  assert.equal(phone.button.getAttribute('aria-expanded'), 'true', 'manual compact choice restored');
  phone.resize(1200);
  assert.equal(phone.button.getAttribute('aria-expanded'), 'false', 'manual wide choice restored');
  phone.replaceButton(true);
  assert.equal(phone.button.getAttribute('aria-expanded'), 'false', 'replacement control restores preference');
  assert.deepEqual(JSON.parse(phone.storage.get(preferenceKey)), { compact: true, expanded: false });
});

test('Android insets track scale and disposal removes the presentation', () => {
  const phone = fixture();
  phone.hook.update(layout);
  phone.flush();
  assert.equal(phone.styles.get('--codex-foldable-left-inset'), '40px');
  assert.equal(phone.styles.get('--codex-foldable-bottom-inset'), '32px');
  phone.hook.update({ foldable: true, insets: { left: 120, bottom: 80 } });
  phone.flush();
  assert.equal(phone.styles.get('--codex-foldable-left-inset'), '60px');
  assert.equal(phone.styles.get('--codex-foldable-bottom-inset'), '40px');
  phone.hook.dispose();
  assert.equal(phone.attributes.size, 0);
  assert.equal(phone.styles.size, 0);
  assert.equal(phone.sheets.some(sheet => sheet.isConnected), false);
  assert.equal(phone.hook, undefined);
});
