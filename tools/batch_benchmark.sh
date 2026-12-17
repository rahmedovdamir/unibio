#!/bin/sh
set -eu
umask 077

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
if [ -n "${POSTGRES_BIN:-}" ]; then
    PATH="$POSTGRES_BIN:$PATH"
fi
for command in initdb pg_ctl createdb python3; do
    command -v "$command" >/dev/null || { printf 'Нужна команда %s\n' "$command" >&2; exit 1; }
done
cluster=$(mktemp -d /tmp/unibio-batch-pg.XXXXXX)
port=$(python3 - <<'PY'
import socket
with socket.socket() as receiver:
    receiver.bind(("127.0.0.1", 0))
    print(receiver.getsockname()[1])
PY
)
owner=$(id -un)
cleanup() {
    pg_ctl -D "$cluster/data" -m fast -w stop >/dev/null 2>&1 || true
    # Каталог создан mktemp для тестового кластера. Не трогаем действующие БД.
    rm -rf -- "$cluster"
}
trap cleanup EXIT
initdb -D "$cluster/data" -U "$owner" -A trust --encoding=UTF8 --locale=C >/dev/null
pg_ctl -D "$cluster/data" -l "$cluster/postgres.log" -o "-h 127.0.0.1 -p $port -k $cluster" -w start >/dev/null
createdb -h 127.0.0.1 -p "$port" -U "$owner" unibio_batch_bench
cd "$root/backend/biometric-service"
./mvnw -B -Dtest=EnrollmentBatchBenchmarkTests -Dunibio.batch.benchmark=true test \
    "-Dunibio.batch.jdbc-url=jdbc:postgresql://127.0.0.1:$port/unibio_batch_bench" \
    "-Dspring.datasource.username=$owner" "-Dspring.datasource.password=" \
    "-Dspring.datasource.driver-class-name=org.postgresql.Driver"
