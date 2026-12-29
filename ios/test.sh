#!/usr/bin/env bash
# Tests the iPhone code on a Mac, together with a real Xray server and client.
# Needs XRAY_VERSION, and MigMig.xcodeproj made by xcodegen.
set -euo pipefail
cd "$(dirname "$0")"
t=$(mktemp -d)
trap 'sudo pkill -f "$t/xray" || true' EXIT

curl -fsSL --retry 3 -o "$t/x.zip" "https://github.com/XTLS/Xray-core/releases/download/$XRAY_VERSION/Xray-macos-arm64-v8a.zip"
unzip -q "$t/x.zip" xray -d "$t"

# Homebrew's OpenSSL: the one that comes with macOS cannot make every key type we need.
PATH="$(brew --prefix openssl@3)/bin:$PATH"
export PATH MIGMIG_STATE="$t/state" MIGMIG_XRAY_CONF="$t/conf"
python3 ../server/migmig.py install --render-only --ip 127.0.0.1
code=$(python3 ../server/migmig.py show | grep '^migmig1')
python3 ../server/migmig.py publish --out "$t/update.mig" >/dev/null

# xcodebuild passes TEST_RUNNER_x to the tests as x.
TEST_RUNNER_MIGMIG_CODE="$code" TEST_RUNNER_MIGMIG_OUT="$t/client.json" TEST_RUNNER_MIGMIG_UPDATE="$t/update.mig" \
  xcodebuild test -quiet -project MigMig.xcodeproj -scheme CoreTests -destination 'platform=macOS'

sudo "$t/xray" run -config "$t/conf/config.json" &
"$t/xray" run -config "$t/client.json" &
sleep 3
for user in r0 r1 r2; do
  answer=$(curl -s -m 20 -o /dev/null -w '%{http_code}' -x "http://$user:test@127.0.0.1:18080" https://www.gstatic.com/generate_204 || true)
  echo "route $user: $answer"
  [ "$answer" = 204 ]
done
