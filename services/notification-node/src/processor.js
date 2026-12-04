'use strict';
/**
 * Sends one batch of queued notifications.
 *
 * Rows are claimed with SELECT ... FOR UPDATE SKIP LOCKED, so when two replicas of
 * this worker run, each row is sent by exactly one of them (checklist C-13, EC-20).
 * A failed send is retried on the next batch; after 5 failures the row is marked FAILED.
 */

const MAX_ATTEMPTS = 5;

/** Hides most of an email address in log lines. */
function maskEmail(address) {
  const at = String(address).indexOf('@');
  return at > 1 ? address[0] + '***' + address.slice(at) : '***';
}

/**
 * @param {object} client  a connected pg client (or a fake in tests) with query(text, params)
 * @param {function} send   async (notification) => void; throws when sending fails
 * @param {number} batchSize
 * @returns {Promise<{sent:number, failed:number}>}
 */
async function processBatch(client, send, batchSize = 10) {
  let sent = 0;
  let failed = 0;
  await client.query('BEGIN');
  try {
    const { rows } = await client.query(
      `SELECT id, kind, recipient, subject, body, attempts FROM notifications
       WHERE status = 'PENDING' ORDER BY created_at LIMIT $1 FOR UPDATE SKIP LOCKED`,
      [batchSize]
    );
    for (const row of rows) {
      try {
        await send(row);
        await client.query("UPDATE notifications SET status = 'SENT', sent_at = now(), attempts = attempts + 1 WHERE id = $1", [row.id]);
        sent++;
      } catch (error) {
        const status = row.attempts + 1 >= MAX_ATTEMPTS ? 'FAILED' : 'PENDING';
        await client.query(
          'UPDATE notifications SET status = $2, attempts = attempts + 1, last_error = $3 WHERE id = $1',
          [row.id, status, String(error.message).slice(0, 500)]
        );
        failed++;
      }
    }
    await client.query('COMMIT');
  } catch (error) {
    await client.query('ROLLBACK');
    throw error;
  }
  return { sent, failed };
}

module.exports = { processBatch, maskEmail, MAX_ATTEMPTS };
