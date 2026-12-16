-- Idempotent local bootstrap. No existing database, role or volume is removed.
SELECT format('CREATE DATABASE identity OWNER %I', current_user)
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = 'identity')\gexec
