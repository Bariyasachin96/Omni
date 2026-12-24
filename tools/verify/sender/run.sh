#!/usr/bin/env bash
# EASY VOICE SENDER, sending (sender/.../FcmSender.kt; owner, 2026-12-16): the REAL
# file, on the JVM, against a local stand-in for Google's two endpoints -- the OAuth
# token exchange (token_uri) and FCM HTTP v1's messages:send. Checked against
# Google's documents:
#   - the assertion is a JWT: header {"alg":"RS256","typ":"JWT"}, claims iss (the
#     key's client_email), scope firebase.messaging, aud (token_uri), iat, exp =
#     iat + 3600 ("a maximum of 1 hour"), base64url without padding; its signature
#     verifies with the key's public half -- in Java AND, independently, with
#     openssl (RSA PKCS#1 v1.5, SHA-256: what Google verifies);
#   - the form is grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=;
#   - the send carries "Bearer <access_token>", a data message ONLY (no
#     "notification"), topic "announcements" (Easy Voice's Announcements.TOPIC),
#     android priority HIGH, data exactly title, body and -- only when given -- link;
#   - Google's two error shapes come back as their own reason; a key file that is
#     not a service account key (google-services.json, no private key, a broken
#     key) is refused at import.
# The key is a fresh RSA 2048 PKCS#8 PEM from openssl, the shape Google issues.
# EV_NEG=normal|longexp|noaud|topic|link|padding|redirect breaks FcmSender: must FAIL.
set -euo pipefail
HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
ROOT=$(cd "$HERE/../../.." && pwd)
SRC=${EV_SRC:-$ROOT/sender/src/main/java/com/sachinbaria/easyvoice/sender/FcmSender.kt}
KOTLINC=${KOTLINC:-$ROOT/tools/.cache/kotlinc/bin/kotlinc}
STDLIB=$ROOT/tools/.cache/kotlinc/lib/kotlin-stdlib.jar
# Android's own org.json, as a jar (the app's JSON is the platform's).
JSON=$ROOT/tools/.cache/android-json-0.0.20131108.vaadin1.jar
[ -f "$JSON" ] || { echo "missing $JSON (tools/bootstrap.sh)"; exit 1; }
WORK=${EV_WORK:-${TMPDIR:-/tmp}}/ev-verify-sender
rm -rf "$WORK"; mkdir -p "$WORK/out"
cp "$SRC" "$WORK/FcmSender.kt"
f=$WORK/FcmSender.kt
case "${EV_NEG:-}" in
  "") ;;
  normal)  sed -i 's/put("priority", "HIGH")/put("priority", "NORMAL")/' "$f" ;;
  longexp) sed -i 's/nowSeconds + 3600/nowSeconds + 7200/' "$f" ;;
  noaud)   sed -i 's/\.put("aud", account\.tokenUri)/.put("aud", "https:\/\/example.com")/' "$f" ;;
  topic)   sed -i 's/const val TOPIC = "announcements"/const val TOPIC = "announcement"/' "$f" ;;
  link)    sed -i 's/if (link\.isNotEmpty()) data\.put("link", link)/data.put("link", link)/' "$f" ;;
  padding) sed -i 's/Base64\.getUrlEncoder()\.withoutPadding()/Base64.getUrlEncoder()/' "$f" ;;
  redirect) sed -i '/connection.instanceFollowRedirects = false/d' "$f" ;;
  *) echo "unknown EV_NEG=$EV_NEG"; exit 2 ;;
esac
if [ -n "${EV_NEG:-}" ] && cmp -s "$SRC" "$f"; then echo "EV_NEG=$EV_NEG changed nothing"; exit 2; fi
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$WORK/key.pem" 2>/dev/null
openssl pkey -in "$WORK/key.pem" -pubout -out "$WORK/pub.pem"
"$KOTLINC" -cp "$JSON" -d "$WORK/out" "$f" "$HERE/Harness.kt" 2>&1 | grep -v "^warning:" || true
[ -f "$WORK/out/HarnessKt.class" ] || { echo "compile failed"; exit 1; }
status=0
# COMPILE ONLY: build the harness and stop (tools/ci/harness-compile.sh).
[ "${EV_COMPILE_ONLY:-0}" = 1 ] && exit 0

java -cp "$WORK/out:$JSON:$STDLIB" HarnessKt "$WORK" || status=1
if [ -f "$WORK/jwt-sig.bin" ]; then
  if openssl dgst -sha256 -verify "$WORK/pub.pem" -signature "$WORK/jwt-sig.bin" "$WORK/jwt-input.txt" >/dev/null 2>&1; then
    echo "openssl: the JWT's signature verifies (RS256 over header.claims)"
  else
    echo "PROBLEM: openssl does not verify the JWT's signature"; status=1
  fi
fi
[ $status = 0 ] && echo "ALL PASS" || { echo "FAILED"; exit 1; }
