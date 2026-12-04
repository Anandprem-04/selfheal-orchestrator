-- =====================================================================
-- Shop database: the business data of the demo services
-- =====================================================================
-- Used by: auth-java, catalogue-python, order-php, payment-java,
--          notification-node.
-- Never read or written by the orchestrator (business data and
-- orchestrator records are kept apart; see docs/06-database.md).
--
-- This file runs once, when the shop-db container starts with an
-- empty volume. To run it again, remove the volume:
--     docker compose down
--     docker volume rm selfheal_shopdata
--
-- Money is stored in paise (1 rupee = 100 paise) as BIGINT, so no
-- rounding errors can occur.
-- All times are TIMESTAMPTZ and are stored in UTC.
-- =====================================================================

-- ---------------------------------------------------------------------
-- users: customers and staff who can log in through auth-java
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
    id            BIGSERIAL    PRIMARY KEY,
    username      VARCHAR(60)  NOT NULL UNIQUE,
    password_hash VARCHAR(100) NOT NULL,            -- BCrypt, never plain text
    full_name     VARCHAR(120) NOT NULL,
    email         VARCHAR(160) NOT NULL UNIQUE,
    role          VARCHAR(20)  NOT NULL DEFAULT 'CUSTOMER'
                  CHECK (role IN ('CUSTOMER', 'STAFF')),
    active        BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- ---------------------------------------------------------------------
-- products: the catalogue served by catalogue-python
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS products (
    id           BIGSERIAL    PRIMARY KEY,
    sku          VARCHAR(40)  NOT NULL UNIQUE,
    name         VARCHAR(160) NOT NULL,
    description  TEXT         NOT NULL DEFAULT '',
    price_paise  BIGINT       NOT NULL CHECK (price_paise > 0),
    currency     CHAR(3)      NOT NULL DEFAULT 'INR',
    stock        INTEGER      NOT NULL DEFAULT 0 CHECK (stock >= 0),
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_products_active ON products (active) WHERE active;

-- ---------------------------------------------------------------------
-- orders and order_items: written by order-php
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS orders (
    id           BIGSERIAL    PRIMARY KEY,
    user_id      BIGINT       NOT NULL REFERENCES users (id),
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                 CHECK (status IN ('PENDING', 'PAID', 'CANCELLED')),
    total_paise  BIGINT       NOT NULL CHECK (total_paise >= 0),
    currency     CHAR(3)      NOT NULL DEFAULT 'INR',
    -- Client-supplied key so a repeated "place order" click creates one order only
    request_key  VARCHAR(80)  UNIQUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_orders_user ON orders (user_id, created_at DESC);

CREATE TABLE IF NOT EXISTS order_items (
    id                BIGSERIAL PRIMARY KEY,
    order_id          BIGINT    NOT NULL REFERENCES orders (id) ON DELETE CASCADE,
    product_id        BIGINT    NOT NULL REFERENCES products (id),
    quantity          INTEGER   NOT NULL CHECK (quantity > 0),
    unit_price_paise  BIGINT    NOT NULL CHECK (unit_price_paise > 0),
    UNIQUE (order_id, product_id)
);

-- ---------------------------------------------------------------------
-- payments: written by payment-java
-- ---------------------------------------------------------------------
-- idempotency_key is UNIQUE: a customer who presses Pay twice after a
-- timeout sends the same key, and the second request returns the first
-- payment instead of charging again (edge case EC-21).
CREATE TABLE IF NOT EXISTS payments (
    id               BIGSERIAL    PRIMARY KEY,
    order_id         BIGINT       NOT NULL REFERENCES orders (id),
    idempotency_key  VARCHAR(80)  NOT NULL UNIQUE,
    amount_paise     BIGINT       NOT NULL CHECK (amount_paise > 0),
    currency         CHAR(3)      NOT NULL DEFAULT 'INR',
    status           VARCHAR(20)  NOT NULL
                     CHECK (status IN ('SUCCEEDED', 'FAILED')),
    provider_ref     VARCHAR(80)  NOT NULL,
    served_by        VARCHAR(80)  NOT NULL DEFAULT '',   -- replica host name, for demos
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- At most one successful payment per order, whatever the key
CREATE UNIQUE INDEX IF NOT EXISTS uq_payments_one_success
    ON payments (order_id) WHERE status = 'SUCCEEDED';

-- ---------------------------------------------------------------------
-- notifications: an outbox read by notification-node
-- ---------------------------------------------------------------------
-- order-php and payment-java insert a row; the worker sends it.
-- The worker claims rows with SELECT ... FOR UPDATE SKIP LOCKED, so two
-- worker replicas never send the same notification twice (EC-20).
CREATE TABLE IF NOT EXISTS notifications (
    id          BIGSERIAL    PRIMARY KEY,
    kind        VARCHAR(40)  NOT NULL,            -- ORDER_PLACED, PAYMENT_RECEIVED
    recipient   VARCHAR(160) NOT NULL,
    subject     VARCHAR(200) NOT NULL,
    body        TEXT         NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING'
                CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    attempts    INTEGER      NOT NULL DEFAULT 0,
    last_error  TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    sent_at     TIMESTAMPTZ
);

CREATE INDEX IF NOT EXISTS idx_notifications_pending
    ON notifications (created_at) WHERE status = 'PENDING';
