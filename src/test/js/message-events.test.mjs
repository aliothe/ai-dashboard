import assert from 'node:assert/strict';
import test from 'node:test';

test('SSE reconnect and message notifications refresh the inbox independently of board activity', async () => {
  let appType;
  globalThis.HTMLElement = class {};
  globalThis.customElements = { define(name, type) { if (name === 'dashboard-app') appType = type; } };
  await import('../../main/resources/META-INF/resources/js/components/dashboard-app.js');
  const stream = new EventTarget();
  const root = new EventTarget();
  let refreshes = 0;
  let boardUpdates = 0;
  root.getElementById = id => {
    assert.equal(id, 'message-inbox');
    return { refresh() { refreshes++; } };
  };
  const app = Object.assign(Object.create(appType.prototype), {
    _eventClient: stream, shadowRoot: root, syncHeader() {},
    _eventMatchesActivityScope: () => false,
    _scheduleRefresh() { boardUpdates++; }
  });
  app._bindEvents();
  for (const connected of [true, false, true]) {
    stream.dispatchEvent(new CustomEvent('connection-change', { detail: { connected } }));
  }
  assert.equal(refreshes, 2);
  stream.dispatchEvent(new CustomEvent('dashboard-event', { detail: { type: 'message.updated' } }));
  assert.equal(refreshes, 3);
  assert.equal(boardUpdates, 0);
  stream.dispatchEvent(new CustomEvent('dashboard-event', { detail: { type: 'task.updated' } }));
  assert.equal(boardUpdates, 1);
});
