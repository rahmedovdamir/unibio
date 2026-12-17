#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
umask 077
set -C
# Повторный запуск не должен заменить ключи уже зашифрованных данных.
{
  while IFS='=' read -r name value; do
    case "$name" in
      *_PASSWORD) value=$(openssl rand -hex 24) ;;
      *_KEY) value=$(openssl rand -base64 32) ;;
      UNIBIO_HTTPS_PORT) ;;
      *) continue ;;
    esac
    printf '%s=%s\n' "$name" "$value"
  done < .env.example
} > .env.pulse.local
