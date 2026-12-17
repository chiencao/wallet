-- nexxo-fp: fd942b76
-- Local Postgres for the three systems (docker compose and system-tests). In real life they are three companies
-- with three databases on three servers; here one server holds three databases, each owned by its own login, and
-- no login can even connect to another system's database. Dev-only passwords (production uses its own).
CREATE ROLE wallet LOGIN PASSWORD 'wallet';
CREATE ROLE bank LOGIN PASSWORD 'bank';
CREATE ROLE shop LOGIN PASSWORD 'shop';

CREATE DATABASE wallet OWNER wallet;
CREATE DATABASE bank OWNER bank;
CREATE DATABASE shop OWNER shop;

REVOKE ALL ON DATABASE wallet FROM PUBLIC;
REVOKE ALL ON DATABASE bank FROM PUBLIC;
REVOKE ALL ON DATABASE shop FROM PUBLIC;
