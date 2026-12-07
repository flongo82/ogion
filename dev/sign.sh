#!/usr/bin/env bash
# Creates Ogion's signing key in secrets/ (outside git), if it is not there yet.
# Keep it: with a different key Android refuses the update and the app must be
# uninstalled, losing its data (Telegram login included).
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DIR="$ROOT/secrets"
KEYSTORE="$DIR/ogion.jks"
PROPS="$DIR/firma.properties"

if [[ -f "$KEYSTORE" ]]; then
    echo "The signing key already exists: $KEYSTORE"
    exit 0
fi

umask 077
mkdir -p "$DIR"
OGION_STOREPASS="$(head -c 32 /dev/urandom | base64 | tr -d '/+=\n')"
export OGION_STOREPASS
keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 -alias ogion \
    -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Ogion" \
    -storepass:env OGION_STOREPASS
# In PKCS12 the key uses the same password as the keystore.
cat > "$PROPS" <<EOF
storePassword=$OGION_STOREPASS
keyAlias=ogion
keyPassword=$OGION_STOREPASS
EOF
echo "Signing key created: $KEYSTORE (password in $PROPS)"
