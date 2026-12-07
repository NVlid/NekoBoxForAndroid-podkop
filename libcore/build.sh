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
"$GOPATH"/bin/gomobile-matsuri bind -v -androidapi 21 -cache "$(realpath $BUILD)" -trimpath -ldflags="-s -w $ldflags" -tags="$tags" . || exit 1
python3 ../buildScript/check_native_abis.py libcore.aar || exit 1
rm -r libcore-sources.jar

proj=../app/libs
mkdir -p $proj
cp -f libcore.aar $proj
echo ">> install $(realpath $proj)/libcore.aar"
