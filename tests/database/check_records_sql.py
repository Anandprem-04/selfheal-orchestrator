"""Runs every SQL statement of orchestrator/store/PostgresRecordStore.java against a real
PostgreSQL that has the records schema, so a typo in SQL is caught without starting Java.

Used by the CI pipeline (job "database"). To run by hand:
    pip install "psycopg[binary]"
    RECORDS_DSN="host=localhost port=5433 dbname=selfheal user=selfheal password=..." python tests/database/check_records_sql.py
"""
import datetime as dt
import json
import os
import pathlib
import re

import psycopg

ROOT = pathlib.Path(__file__).resolve().parents[2]
SOURCE = ROOT / "orchestrator/src/main/java/com/selfheal/orchestrator/store/PostgresRecordStore.java"


def statements() -> tuple[dict, list]:
    text = SOURCE.read_text(encoding="utf-8")
    block = text[text.index("public static final class Sql"):text.index("private static Map<String, String> purgeStatements")]
    consts = {}
    for m in re.finditer(r'public static final String (\w+) =\s*((?:"(?:[^"\\]|\\.)*"\s*\+?\s*)+);', block):
        consts[m.group(1)] = "".join(re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(2)))
    purge = re.findall(r'm\.put\("(\w+)", "([^"]+)"\)', text)
    return consts, purge


def main() -> None:
    consts, purge = statements()
    now = dt.datetime.now(dt.timezone.utc)
    with psycopg.connect(os.environ["RECORDS_DSN"], autocommit=True) as c:
        def q(name, args):
            cur = c.execute(consts[name].replace("?", "%s"), args)
            return cur.fetchall() if cur.description else None

        did = q("INSERT_DECISION", ["inc-1", 1, "payment", "selfheal-payment-1", "abc", "NO_ANSWER", "no answer",
                                    json.dumps([{"action": "REROUTE", "total": 18.5}]), "REROUTE", 18.5, "PENDING", "", now, now])[0][0]
        q("FINISH_DECISION", ["SUCCEEDED", "ok", now, 1234, did])
        jid = q("INSERT_JOURNAL", ["inc-1", "payment", "selfheal-payment-1", "abc", "RESTART", json.dumps({}), now])[0][0]
        q("FINISH_JOURNAL", ["DONE", json.dumps({"b": 2}), now, jid])
        q("INSERT_JOURNAL", ["inc-2", "payment", "selfheal-payment-1", "abc", "RESTART", json.dumps({}), now])
        assert len(q("OPEN_JOURNAL", [])) == 1
        q("ABANDON_JOURNAL", [now, "restart"])
        assert len(q("OPEN_JOURNAL", [])) == 0
        q("UPSERT_ESTIMATE", ["payment", "RESTART", 19.0, 0.9, 0, now])
        q("UPSERT_ESTIMATE", ["payment", "RESTART", 18.0, 0.45, 1, now])
        assert len(q("LOAD_ESTIMATES", [])) == 1
        q("INSERT_RESTART", ["payment", "selfheal-payment-1", "abc", "RESTART", "NO_ANSWER", now])
        q("INSERT_ALERT", ["WARNING", "REPLICA_FAILED", "payment", "s", "t", "m", "DASHBOARD", "SENT", now, now])
        minute = now.replace(second=0, microsecond=0)
        for _ in range(2):
            q("UPSERT_MINUTE", ["selfheal-payment-1", minute, "payment", "healthy", 30, 0, 12.5, 40, 100, 1, 22.5, 310.0])
        q("UPSERT_PREFLIGHT", ["payment", "PF-A", "WARNING", "a", now, now])
        q("UPSERT_PREFLIGHT", ["payment", "PF-A", "WARNING", "a again", now, now])
        q("UPSERT_PREFLIGHT", ["payment", "PF-B", "WARNING", "b", now, now])
        q("FIX_PREFLIGHT", [now, "payment", ["PF-B"]])
        assert [r[1] for r in q("OPEN_PREFLIGHT", [])] == ["PF-B"]
        dep = q("INSERT_DEPLOYMENT", ["payment", "sha256:a", "sha256:b", "1", "2", now])[0][0]
        q("FINISH_DEPLOYMENT", ["SUCCEEDED", now, dep])
        q("INSERT_AUDIT", ["admin", "LOGIN", "", json.dumps({}), "127.0.0.1", now])
        q("INSERT_CAPTURED_LOGS", ["inc-1", "payment", "s", "line", now])
        assert len(q("RECENT_DECISIONS", [None, None, 10])) == 1
        assert len(q("RECENT_DECISIONS", ["other", "other", 10])) == 0
        assert len(q("RECENT_ALERTS", [10])) == 1
        assert len(q("RECENT_DEPLOYMENTS", [10])) == 1
        assert len(q("RECENT_AUDIT", [10])) == 1
        for _, sql in purge:
            c.execute(sql.replace("?", "%s"), [now - dt.timedelta(days=30)])
    print(f"All {len(consts)} statements and {len(purge)} clean-up statements ran correctly.")


if __name__ == "__main__":
    main()
