# Database files

| File | Used by | Runs when |
|---|---|---|
| `postgres/shop/01_schema.sql` | shop-db (business data of the demo services) | The first time shop-db starts with an empty volume |
| `postgres/shop/02_seed.sql` | shop-db | Right after the schema: 3 demo users (password `Demo@123`) and 8 products |
| `postgres/records/01_schema.sql` | records-db (the orchestrator's records) | The first time records-db starts with an empty volume |

Every statement uses `IF NOT EXISTS` or `ON CONFLICT`, so each file is safe to run again by hand. Every table and column is explained in `docs/06-database.md`, with commands to connect, reset and back up.
