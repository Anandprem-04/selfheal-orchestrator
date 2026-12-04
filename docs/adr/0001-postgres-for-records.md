# ADR 0001: PostgreSQL for the orchestrator's records

Status: accepted, December 2026

## Context

Architecture v3 planned the records (decisions, journal, estimates, alerts, minute summaries, pre-flight findings, deployments, audit, captured logs) in a SQLite file, to avoid running a database server. The project team asked for a PostgreSQL schema. The demo shop already runs PostgreSQL, and the "two orchestrators" feature in Part 12.3 needs a shared database anyway.

## Decision

Records go into PostgreSQL 16 in their own container, `records-db`, on the control network, separate from the business database. The code talks to it only through the `RecordStore` interface (`PostgresRecordStore`), so SQLite or another store can be added as a new class later. Schema: `database/postgres/records/01_schema.sql`.

## Consequences

The records database is one more container (about 30 MB of memory when idle). To keep rule 1 (healing never depends on anything but Docker), records are best effort: the orchestrator starts without records-db, queues writes in memory and retries them, and the `Reconciler` finds interrupted replaces from Docker's own state (the `-old-` container) rather than only from the journal. The orchestrator's own health does not include the database.
