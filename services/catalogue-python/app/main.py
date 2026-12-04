"""catalogue-python: the product catalogue, a FastAPI demo service.

GET  /api/catalogue/products?q=      list products
GET  /api/catalogue/products/{id}    one product
GET  /health                         {"status": "UP", "version": "..."}  (checked by the orchestrator)
POST /fault/{mode}                   demo fault injection, see app/faults.py

Start: uvicorn app.main:app --host 0.0.0.0 --port 8000
Listening on 0.0.0.0, not 127.0.0.1, so the orchestrator can reach it (health contract rule 5).
"""
import os
import socket
from contextlib import asynccontextmanager
from typing import Optional

from fastapi import Depends, FastAPI, Header, HTTPException, Request
from fastapi.responses import JSONResponse

from app.faults import MODES, FaultState
from app.repository import ProductRepository, dsn_from_environment

APP_VERSION = os.getenv("APP_VERSION", "1.0.0")
SERVED_BY = socket.gethostname()

faults = FaultState.from_environment()
_repository: Optional[ProductRepository] = None


@asynccontextmanager
async def lifespan(_: FastAPI):
    global _repository
    _repository = ProductRepository(dsn_from_environment())
    _repository.open()
    yield
    _repository.close()


app = FastAPI(title="catalogue", version=APP_VERSION, lifespan=lifespan, docs_url=None, redoc_url=None)


def repository() -> ProductRepository:
    if _repository is None:
        raise HTTPException(status_code=503, detail="starting")
    return _repository


@app.middleware("http")
async def fault_middleware(request: Request, call_next):
    path = request.url.path
    if not path.startswith("/fault/"):
        status = await faults.before_request(path == "/health")
        if status is not None:
            return JSONResponse({"error": "fault injection: error mode"}, status_code=status)
    return await call_next(request)


@app.get("/health")
def health():
    # Checks only this process. Never the database: a slow database must not fail every service.
    return {"status": "UP", "version": APP_VERSION}


@app.get("/api/catalogue/products")
def list_products(q: Optional[str] = None, limit: int = 50, repo: ProductRepository = Depends(repository)):
    limit = max(1, min(limit, 200))
    try:
        products = repo.list(q, limit)
    except Exception as error:  # the database is down or slow
        raise HTTPException(status_code=503, detail="catalogue temporarily unavailable") from error
    return {"products": products, "count": len(products), "served_by": SERVED_BY}


@app.get("/api/catalogue/products/{product_id}")
def get_product(product_id: int, repo: ProductRepository = Depends(repository)):
    try:
        product = repo.get(product_id)
    except Exception as error:
        raise HTTPException(status_code=503, detail="catalogue temporarily unavailable") from error
    if product is None:
        raise HTTPException(status_code=404, detail="product not found")
    return {**product, "served_by": SERVED_BY}


@app.post("/fault/{mode}")
def fault(mode: str, x_fault_token: Optional[str] = Header(default=None)):
    if not faults.token_ok(x_fault_token):
        raise HTTPException(status_code=403, detail="fault injection is disabled or the token is wrong")
    if mode not in MODES:
        raise HTTPException(status_code=400, detail="unknown mode")
    faults.switch(mode)
    return {"fault": mode}
