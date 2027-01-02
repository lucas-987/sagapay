#!/bin/bash
# Keycloak reads the administrator's password and the users' passwords, which the realm file refers
# to by name, from its environment only. This script hands them over from the mounted files, so that
# the container's configuration, which `docker inspect` shows, holds none. Each line of the users'
# file is exported as it is, never evaluated: a password may hold any character.
set -eu

admin_password_file=/run/secrets/keycloak_admin_password
user_passwords_file=/run/secrets/keycloak.env

for file in "$admin_password_file" "$user_passwords_file"; do
  [ -r "$file" ] || { echo "cannot read $file" >&2; exit 1; }
done

KC_BOOTSTRAP_ADMIN_PASSWORD=$(< "$admin_password_file")
[ -n "$KC_BOOTSTRAP_ADMIN_PASSWORD" ] || { echo "empty keycloak_admin_password" >&2; exit 1; }
export KC_BOOTSTRAP_ADMIN_PASSWORD

number=0
while IFS= read -r line || [ -n "$line" ]; do
  number=$((number + 1))
  line=${line%$'\r'}
  [[ $line =~ ^[[:space:]]*(#|$) ]] && continue
  # Checked first: export also accepts a name with no value, and reads a leading dash as an option.
  # The shell's own message would print the line, and the password in it.
  { [[ $line =~ ^[A-Za-z_][A-Za-z0-9_]*= ]] && export "$line" 2>/dev/null; } ||
    { echo "keycloak.env: line $number is not NAME=value" >&2; exit 1; }
done < "$user_passwords_file"

exec /opt/keycloak/bin/kc.sh "$@"
