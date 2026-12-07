#!/bin/bash

source ./env_java.sh || true
source ../buildScript/init/env_ndk.sh
source ../buildScript/lib/core/get_source_env.sh

BUILD=".build"

rm -rf $BUILD/android \
  $BUILD/java \
  $BUILD/javac-output \
  $BUILD/src

if [ -z "$GOPATH" ]; then
  GOPATH=$(go env GOPATH)
fi

# badlinkname selects the core's low-level TLS and read-wait helpers.
tags='with_gvisor,with_quic,with_wireguard,with_utls,with_clash_api,badlinkname'
ldflags="-checklinkname=0 -X github.com/sagernet/sing-box/constant.Version=$CORE_VERSION"

go test -tags="$tags" -ldflags="$ldflags" ./... || exit 1

export GOBIND=gobind-matsuri
build_log=$(mktemp) || exit 1
trap 'rm -f "$build_log"' EXIT
for attempt in 1 2 3; do
  "$GOPATH"/bin/gomobile-matsuri bind -v -androidapi 21 -cache "$(realpath "$BUILD")" \
    -trimpath -ldflags="-s -w $ldflags" -tags="$tags" . 2>&1 | tee "$build_log"
  status=${PIPESTATUS[0]}
  if [ "$status" -eq 0 ]; then
    break
  fi
  # Each ABI runs its own `go mod tidy`. Retry a transport failure with the
  # module and build caches already populated by the first attempt.
  if [ "$attempt" -eq 3 ] ||
    ! grep -q 'go mod tidy.*failed' "$build_log" ||
    ! grep -Eiq 'stream error|connection reset|TLS handshake timeout|i/o timeout|unexpected EOF|50[234] (Bad Gateway|Service Unavailable|Gateway Timeout)' "$build_log"; then
    exit "$status"
  fi
  echo "Go dependency download interrupted; retrying gomobile (attempt $((attempt + 1))/3)"
  sleep "$((attempt * 2))"
done
python3 ../buildScript/check_native_abis.py libcore.aar || exit 1
rm -r libcore-sources.jar

proj=../app/libs
mkdir -p $proj
cp -f libcore.aar $proj
echo ">> install $(realpath $proj)/libcore.aar"
