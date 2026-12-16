-- Создаём только новую БД/роль; существующие данные и пароли не меняем.
\getenv biometric_password BIOMETRIC_DB_PASSWORD
\if :{?biometric_password}
\else
\set biometric_password biometric
\endif
SELECT format('CREATE ROLE biometric LOGIN PASSWORD %L', :'biometric_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'biometric')\gexec
SELECT 'CREATE DATABASE biometric OWNER biometric'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'biometric')\gexec
REVOKE ALL ON DATABASE biometric FROM PUBLIC;
