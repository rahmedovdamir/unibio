-- Создаём только новую БД/роль; существующие данные и пароли не меняем.
\getenv attendance_password ATTENDANCE_DB_PASSWORD
\if :{?attendance_password}
\else
\set attendance_password attendance
\endif
SELECT format('CREATE ROLE attendance LOGIN PASSWORD %L', :'attendance_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'attendance')\gexec
SELECT 'CREATE DATABASE attendance OWNER attendance'
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'attendance')\gexec
REVOKE ALL ON DATABASE attendance FROM PUBLIC;
