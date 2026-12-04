'use strict';
/**
 * notification-node: a background worker with no web port.
 *
 * Every 2 seconds it sends queued notifications from the shop database (it only logs
 * them; a real service would call an email or SMS provider here).
 *
 * The orchestrator watches it with the label selfheal.check: "process": it is healthy
 * while it runs, and a crash is noticed from Docker's "die" event.
 *
 * On SIGTERM (docker stop) it finishes the batch in progress, closes the database and
 * exits with code 0, so no notification is half sent (checklist C-09).
 */
const os = require('os');
const { Pool } = require('pg');
const { processBatch, maskEmail } = require('./processor');

const INTERVAL_MS = Number(process.env.POLL_INTERVAL_MS || 2000);
const pool = new Pool({
  host: process.env.DB_HOST || 'shop-db',
  port: Number(process.env.DB_PORT || 5432),
  database: process.env.DB_NAME || 'shop',
  user: process.env.DB_USER || 'shop',
  password: process.env.DB_PASSWORD || '',
  max: 2,
  connectionTimeoutMillis: 3000,
});
pool.on('error', (error) => log('database connection lost: ' + error.message));

let stopping = false;
let busy = Promise.resolve();

function log(message) {
  console.log(`${new Date().toISOString()} [notification-node ${os.hostname()}] ${message}`);
}

async function send(notification) {
  log(`sending ${notification.kind} to ${maskEmail(notification.recipient)}: ${notification.subject}`);
}

async function tick() {
  if (stopping) {
    return;
  }
  let client;
  try {
    client = await pool.connect();
    const { sent, failed } = await processBatch(client, send);
    if (sent || failed) {
      log(`batch done: ${sent} sent, ${failed} failed`);
    }
  } catch (error) {
    // The database may be late or restarting; try again on the next tick (checklist C-07)
    log('batch skipped: ' + error.message);
  } finally {
    if (client) {
      client.release();
    }
  }
}

const timer = setInterval(() => {
  busy = busy.then(tick);
}, INTERVAL_MS);

async function shutdown(signal) {
  if (stopping) {
    return;
  }
  stopping = true;
  log(`${signal} received: finishing the batch in progress`);
  clearInterval(timer);
  await busy;
  await pool.end();
  log('stopped cleanly');
  process.exit(0);
}

process.on('SIGTERM', () => shutdown('SIGTERM'));
process.on('SIGINT', () => shutdown('SIGINT'));
log(`started; polling every ${INTERVAL_MS} ms`);
