#!/usr/bin/env bash
# Runs a real Xray server and client on this machine, with the configs made by
# server/migmig.py and by the app, and opens a page through every route.
set -euo pipefail
cd "$(dirname "$0")/.."
t=$(mktemp -d)
trap 'sudo pkill -f "$t/xray" || true' EXIT
curl -fsSL --retry 3 -o "$t/x.zip" "https://github.com/XTLS/Xray-core/releases/download/$XRAY_VERSION/Xray-linux-64.zip"
unzip -q "$t/x.zip" xray -d "$t"
export MIGMIG_XRAY="$t/xray" MIGMIG_STATE="$t/state" MIGMIG_XRAY_CONF="$t/conf"
python3 server/migmig.py install --render-only --ip 127.0.0.1
MIGMIG_CODE=$(python3 server/migmig.py show | grep '^migmig1')
export MIGMIG_CODE MIGMIG_OUT="$t/client.json"
gradle --no-daemon :app:testReleaseUnitTest
sudo "$t/xray" run -config "$t/conf/config.json" &
"$t/xray" run -config "$t/client.json" &
sleep 3
for user in r0 r1 r2 r3; do
  code=$(curl -s -m 20 -o /dev/null -w '%{http_code}' -x "http://$user:test@127.0.0.1:18080" https://www.gstatic.com/generate_204 || true)
  echo "route $user: $code"
  [ "$code" = 204 ]
done
