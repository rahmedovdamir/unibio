#!/bin/sh
set -eu
umask 077

root=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
out=${1:-"$root/infrastructure/https/dev-certs"}
# Не заменяем уже выданные документы и не меняем доверенные CA компьютера.
mkdir -m 700 -- "$out"
tmp=$(mktemp -d)
cleanup() {
    rm -f -- "$tmp/ca.key" "$tmp/ca.srl" "$tmp/cert.cnf" "$tmp/localhost.csr"
    rmdir -- "$tmp"
}
trap cleanup EXIT
cat >"$tmp/cert.cnf" <<'CERT'
[req]
distinguished_name = default_name
[default_name]
[ca]
basicConstraints = critical,CA:true,pathlen:0
keyUsage = critical,keyCertSign,cRLSign
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid:always
[server]
basicConstraints = critical,CA:false
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid,issuer
subjectAltName = DNS:localhost,IP:127.0.0.1
CERT

openssl req -new -x509 -batch -newkey rsa:3072 -nodes -days 7 -subj '/CN=UniBio local development CA' \
    -config "$tmp/cert.cnf" -extensions ca -keyout "$tmp/ca.key" -out "$out/ca.crt"
openssl req -new -batch -newkey rsa:2048 -nodes -subj '/CN=localhost' -config "$tmp/cert.cnf" \
    -keyout "$out/localhost.key" -out "$tmp/localhost.csr"
openssl x509 -req -days 7 -in "$tmp/localhost.csr" -CA "$out/ca.crt" -CAkey "$tmp/ca.key" \
    -CAserial "$tmp/ca.srl" -CAcreateserial -extfile "$tmp/cert.cnf" -extensions server -out "$out/localhost.crt"
openssl verify -purpose sslserver -verify_hostname localhost -CAfile "$out/ca.crt" "$out/localhost.crt"
printf 'Тестовый CA и сертификат: %s\n' "$out"
