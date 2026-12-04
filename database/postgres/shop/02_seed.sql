-- =====================================================================
-- Demo data for the shop database
-- =====================================================================
-- Every demo user has the password:  Demo@123
-- The hashes below are BCrypt ($2a$, cost 10). Change them before any
-- real use. To make a new hash on your machine:
--     docker run --rm python:3.12-slim sh -c "pip -q install bcrypt && python -c \"import bcrypt;print(bcrypt.hashpw(b'NewPass', bcrypt.gensalt(10, b'2a')).decode())\""
-- =====================================================================

INSERT INTO users (username, password_hash, full_name, email, role) VALUES
    ('priya', '$2a$10$uvjSPMfMUpJ11mjIW7DfAu0LSogBbTD0z7qpA0NwbPxdaVinJassa', 'Priya Sharma', 'priya@example.com', 'CUSTOMER'),
    ('rahul', '$2a$10$N6zKoLoPHAo/EKWLVGyr7uLt7NwL8kjdYGX3NHn0iU13pptfb60B2', 'Rahul Verma',  'rahul@example.com', 'CUSTOMER'),
    ('staff', '$2a$10$iugnpdGbzS.u2RR1.wEPpezC6FdA3M7YLW3Mf8xwANfrSE4eo5gwy', 'Shop Staff',   'staff@example.com', 'STAFF')
ON CONFLICT (username) DO NOTHING;

INSERT INTO products (sku, name, description, price_paise, stock) VALUES
    ('BK-0001', 'Distributed Systems Notes',  'Printed course notes, 220 pages',        49900, 120),
    ('BK-0002', 'Cloud Patterns Handbook',    'Design patterns for cloud services',     79900,  60),
    ('ST-0001', 'Engineering Notebook A4',    'Ruled, 200 pages',                        12000, 500),
    ('ST-0002', 'Gel Pen Set (10)',           'Assorted colours',                         9900, 300),
    ('EL-0001', 'USB-C Cable 1 m',            'Fast charging, braided',                  29900, 150),
    ('EL-0002', 'Wireless Mouse',             '2.4 GHz, silent click',                   59900,  80),
    ('EL-0003', 'Laptop Stand',               'Aluminium, adjustable height',           149900,  40),
    ('EL-0004', 'Noise Cancelling Earbuds',   'Bluetooth 5.3, 30 h battery',            249900,  25)
ON CONFLICT (sku) DO NOTHING;
