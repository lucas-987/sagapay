#!/bin/sh
# The certificate authority of the local Compose stack and the certificate of each party of its TLS
# connections, named after its Compose service. A run keeps what is still valid and creates the rest;
# --replace creates everything anew.
set -eu

AUTHORITY_DAYS=1825
CERTIFICATE_DAYS=365
RENEWAL_DAYS=30
SECONDS_PER_DAY=86400
KEY_CURVE=P-384

replace=false
if [ "${1:-}" = --replace ]; then
  replace=true
  shift
fi
case "$#:${1:-}" in
  0: | 1:[!-]*) ;;
  *)
    echo 'usage: generate-certificates.sh [--replace] [directory]' >&2
    exit 2
    ;;
esac
directory=${1:-$(dirname "$0")/../../certs}
authority=$directory/ca

umask 077
mkdir -p "$authority"
# Only the owner enters the directory, which keeps the keys private on the host. The files of a
# service are readable by everyone, so that its container, which runs as another user, reads them
# through the mount of that one directory.
chmod 700 "$directory"
staging=$(mktemp -d "$directory/.staging.XXXXXX")
trap 'rm -rf "$staging"' EXIT

create_key() {
  openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:"$KEY_CURVE" -out "$1"
}

# usage: is_usable certificate key days_left
is_usable() {
  [ -f "$1" ] && [ -f "$2" ] &&
    openssl x509 -in "$1" -noout -checkend $(($3 * SECONDS_PER_DAY)) >/dev/null &&
    openssl x509 -in "$1" -noout -text | grep -q "NIST CURVE: $KEY_CURVE" &&
    [ "$(openssl x509 -in "$1" -noout -pubkey)" = "$(openssl pkey -in "$2" -pubout)" ]
}

create_authority() {
  cat >"$staging/authority.cnf" <<CONFIG
[req]
distinguished_name = name
x509_extensions = extensions
[name]
[extensions]
basicConstraints = critical, CA:TRUE, pathlen:0
keyUsage = critical, keyCertSign, cRLSign
subjectKeyIdentifier = hash
CONFIG
  create_key "$staging/ca.key"
  openssl req -x509 -new -config "$staging/authority.cnf" -key "$staging/ca.key" -sha384 \
    -subj '/CN=SagaPay local CA' -days "$AUTHORITY_DAYS" -out "$staging/ca.crt"
  chmod 644 "$staging/ca.crt"
  mv -f "$staging/ca.key" "$staging/ca.crt" "$authority/"
}

# usage: create_certificate service extended_key_usage
create_certificate() {
  cat >"$staging/certificate.cnf" <<CONFIG
basicConstraints = critical, CA:FALSE
keyUsage = critical, digitalSignature
extendedKeyUsage = $2
subjectAltName = DNS:$1
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid
CONFIG
  create_key "$staging/tls.key"
  openssl req -new -key "$staging/tls.key" -subj "/CN=$1" -out "$staging/tls.csr"
  openssl x509 -req -in "$staging/tls.csr" -CA "$authority/ca.crt" -CAkey "$authority/ca.key" \
    -set_serial "0x$(openssl rand -hex 16)" -days "$CERTIFICATE_DAYS" -sha384 \
    -extfile "$staging/certificate.cnf" -out "$staging/tls.crt" 2>"$staging/sign.log" || {
    cat "$staging/sign.log" >&2
    return 1
  }
  chmod 644 "$staging/tls.key" "$staging/tls.crt"
  mv -f "$staging/tls.key" "$staging/tls.crt" "$directory/$1/"
}

# The authority is replaced while it still outlives any certificate it could sign.
if [ "$replace" = false ] && is_usable "$authority/ca.crt" "$authority/ca.key" "$CERTIFICATE_DAYS"; then
  echo 'kept certificate authority'
else
  create_authority
  echo 'created certificate authority'
fi

# usage: provide_certificate service extended_key_usage
provide_certificate() {
  target=$directory/$1
  mkdir -p "$target"
  chmod 755 "$target"
  if [ "$replace" = false ] && is_usable "$target/tls.crt" "$target/tls.key" "$RENEWAL_DAYS" &&
    openssl verify -CAfile "$authority/ca.crt" "$target/tls.crt" >/dev/null 2>&1 &&
    openssl x509 -in "$target/tls.crt" -noout -text | grep -qx " *DNS:$1"; then
    echo "kept $1 certificate"
  else
    create_certificate "$1" "$2"
    echo "created $1 certificate"
  fi
  if ! cmp -s "$authority/ca.crt" "$target/ca.crt"; then
    cp "$authority/ca.crt" "$staging/ca.crt"
    chmod 644 "$staging/ca.crt"
    mv -f "$staging/ca.crt" "$target/ca.crt"
  fi
}

provide_certificate keycloak serverAuth
provide_certificate transfer-orchestrator clientAuth
provide_certificate ledger-accounts-service serverAuth
