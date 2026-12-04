"""Reads products from the shop database.

The connection pool keeps retrying in the background, so the service starts even if
the database is a few seconds late (checklist C-07). Nothing here is used by the
health URL: health never depends on the database (health contract rule 4).
"""
import os
from typing import Optional

from psycopg.rows import dict_row
from psycopg_pool import ConnectionPool

_COLUMNS = "id, sku, name, description, price_paise, currency, stock"


class ProductRepository:
    """Product queries. Tests replace this with a fake (see tests/test_main.py)."""

    def __init__(self, dsn: str):
        self._pool = ConnectionPool(dsn, min_size=1, max_size=5, open=False, kwargs={"row_factory": dict_row})

    def open(self) -> None:
        # wait=False: do not block start-up; connections are made when the database is ready
        self._pool.open(wait=False)

    def close(self) -> None:
        self._pool.close()

    def list(self, query: Optional[str] = None, limit: int = 50) -> list[dict]:
        sql = f"SELECT {_COLUMNS} FROM products WHERE active"
        params: list = []
        if query:
            sql += " AND (name ILIKE %s OR sku ILIKE %s)"
            params += [f"%{query}%", f"%{query}%"]
        sql += " ORDER BY id LIMIT %s"
        params.append(limit)
        with self._pool.connection(timeout=3) as conn:
            return conn.execute(sql, params).fetchall()

    def get(self, product_id: int) -> Optional[dict]:
        with self._pool.connection(timeout=3) as conn:
            return conn.execute(f"SELECT {_COLUMNS} FROM products WHERE id = %s AND active", [product_id]).fetchone()


def dsn_from_environment() -> str:
    return (
        f"host={os.getenv('DB_HOST', 'shop-db')} port={os.getenv('DB_PORT', '5432')} "
        f"dbname={os.getenv('DB_NAME', 'shop')} user={os.getenv('DB_USER', 'shop')} "
        f"password={os.getenv('DB_PASSWORD', '')} connect_timeout=3"
    )
