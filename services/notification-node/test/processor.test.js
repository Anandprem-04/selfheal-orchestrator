'use strict';
// Run: npm test   (uses Node's built-in test runner, no extra packages)
const test = require('node:test');
const assert = require('node:assert');
const { processBatch, maskEmail, MAX_ATTEMPTS } = require('../src/processor');

function fakeClient(rows) {
  const queries = [];
  return {
    queries,
    async query(text, params) {
      queries.push({ text: text.replace(/\s+/g, ' ').trim(), params });
      if (text.includes('SELECT')) {
        return { rows };
      }
      return { rows: [] };
    },
  };
}

test('sends every claimed notification in one transaction', async () => {
  const client = fakeClient([{ id: 1, attempts: 0 }, { id: 2, attempts: 0 }]);
  const sent = [];
  const result = await processBatch(client, async (n) => sent.push(n.id));
  assert.deepStrictEqual(result, { sent: 2, failed: 0 });
  assert.deepStrictEqual(sent, [1, 2]);
  assert.strictEqual(client.queries[0].text, 'BEGIN');
  assert.match(client.queries[1].text, /FOR UPDATE SKIP LOCKED/);
  assert.strictEqual(client.queries.at(-1).text, 'COMMIT');
});

test('a failed send is retried later, then marked FAILED', async () => {
  const client = fakeClient([{ id: 1, attempts: 0 }, { id: 2, attempts: MAX_ATTEMPTS - 1 }]);
  const result = await processBatch(client, async () => { throw new Error('provider down'); });
  assert.deepStrictEqual(result, { sent: 0, failed: 2 });
  const updates = client.queries.filter((q) => q.text.startsWith('UPDATE'));
  assert.strictEqual(updates[0].params[1], 'PENDING');
  assert.strictEqual(updates[1].params[1], 'FAILED');
});

test('a database error rolls the batch back', async () => {
  const client = {
    queries: [],
    async query(text) {
      this.queries.push(text);
      if (text.includes('SELECT')) {
        throw new Error('connection lost');
      }
      return { rows: [] };
    },
  };
  await assert.rejects(processBatch(client, async () => {}));
  assert.ok(client.queries.includes('ROLLBACK'));
});

test('email addresses are masked in logs', () => {
  assert.strictEqual(maskEmail('priya@example.com'), 'p***@example.com');
  assert.strictEqual(maskEmail('x'), '***');
});
