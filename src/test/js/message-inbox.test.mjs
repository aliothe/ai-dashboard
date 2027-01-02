import assert from 'node:assert/strict';
import test from 'node:test';

globalThis.HTMLElement = class {};
let Inbox;
globalThis.customElements = { define(_name, component) { Inbox = component; } };
const { collectMessages, groupMessages, isUnread, canReply } =
  await import('../../main/resources/META-INF/resources/js/components/message-inbox.js');

const message = (sequence, overrides = {}) => ({
  id: String(sequence), threadId: 'thread', sequence, sender: { address: 'worker' },
  recipient: 'operator', acknowledgedBy: [], ...overrides
});

test('reconciliation follows sequence cursors and merges duplicate IDs', async () => {
  const calls = [];
  const page = Array.from({ length: 100 }, (_, index) => message(index + 1));
  const result = await collectMessages(async (cursor, size) => {
    calls.push([cursor, size]);
    return cursor === 0 ? page : [message(100, { acknowledgedBy: ['operator'] }), message(101)];
  });
  assert.deepEqual(calls, [[0, 100], [100, 100]]);
  assert.equal(result.length, 101);
  assert.equal(isUnread(result[99]), false);
});

test('filters preserve complete threads and count only actionable inbound messages', () => {
  const outgoing = message(1, { sender: { address: 'operator' }, recipient: '*' });
  const reply = message(2);
  const read = message(3, { threadId: 'other', acknowledgedBy: ['operator'] });
  const directed = message(4, { threadId: 'direct', recipient: 'another-agent' });
  const agentBroadcast = message(5, { recipient: '*', recipientProvenance: 'AUTHENTICATED' });
  const messages = [outgoing, reply, read, directed, agentBroadcast];
  assert.deepEqual(messages.filter(isUnread), [reply]);
  assert.deepEqual(messages.filter(canReply), [reply, read]);
  assert.deepEqual(groupMessages(messages, 'unread'), [[outgoing, reply, agentBroadcast]]);
});

test('a later reply in a broadcast conversation never changes the chosen recipient', () => {
  const first = message(1);
  const later = message(2, { sender: { address: 'different-agent' } });
  const inbox = Object.assign(Object.create(Inbox.prototype), {
    messages: [first, later], threadId: first.threadId, replyTargetId: first.id
  });
  assert.equal(inbox.replyTarget(), first);
});
