"""Tests for catalogue-python. The database is replaced by a fake, so no PostgreSQL is needed.

Run: pip install -r requirements-dev.txt && pytest
"""
import pytest
from fastapi.testclient import TestClient

from app import main


class FakeRepository:
    def __init__(self, fail=False):
        self.fail = fail
        self.products = [
            {"id": 1, "sku": "BK-0001", "name": "Notes", "description": "", "price_paise": 49900, "currency": "INR", "stock": 5},
            {"id": 2, "sku": "EL-0002", "name": "Mouse", "description": "", "price_paise": 59900, "currency": "INR", "stock": 3},
        ]

    def list(self, query=None, limit=50):
        if self.fail:
            raise RuntimeError("database down")
        return [p for p in self.products if not query or query.lower() in p["name"].lower()][:limit]

    def get(self, product_id):
        if self.fail:
            raise RuntimeError("database down")
        return next((p for p in self.products if p["id"] == product_id), None)


@pytest.fixture
def client():
    main.faults.enabled = True
    main.faults.token = "test-fault-token"
    main.faults.switch("reset")
    main.app.dependency_overrides[main.repository] = lambda: FakeRepository()
    with TestClient(main.app) as c:
        yield c
    main.app.dependency_overrides.clear()


def test_health_answers_without_the_database(client):
    main.app.dependency_overrides[main.repository] = lambda: FakeRepository(fail=True)
    response = client.get("/health")
    assert response.status_code == 200
    assert response.json()["status"] == "UP"
    assert "version" in response.json()


def test_products_are_listed_and_searched(client):
    assert client.get("/api/catalogue/products").json()["count"] == 2
    assert client.get("/api/catalogue/products?q=mouse").json()["products"][0]["sku"] == "EL-0002"


def test_one_product_and_not_found(client):
    assert client.get("/api/catalogue/products/1").json()["name"] == "Notes"
    assert client.get("/api/catalogue/products/99").status_code == 404


def test_database_down_gives_503_not_a_crash(client):
    main.app.dependency_overrides[main.repository] = lambda: FakeRepository(fail=True)
    assert client.get("/api/catalogue/products").status_code == 503


def test_fault_needs_the_token(client):
    assert client.post("/fault/error").status_code == 403
    assert client.post("/fault/error", headers={"X-Fault-Token": "wrong"}).status_code == 403


def test_error_mode_breaks_business_requests_but_not_health(client):
    assert client.post("/fault/error", headers={"X-Fault-Token": "test-fault-token"}).status_code == 200
    assert client.get("/api/catalogue/products").status_code == 500
    assert client.get("/health").status_code == 200
    client.post("/fault/reset", headers={"X-Fault-Token": "test-fault-token"})
    assert client.get("/api/catalogue/products").status_code == 200


def test_fault_injection_off_by_default(client):
    main.faults.enabled = False
    assert client.post("/fault/error", headers={"X-Fault-Token": "test-fault-token"}).status_code == 403
