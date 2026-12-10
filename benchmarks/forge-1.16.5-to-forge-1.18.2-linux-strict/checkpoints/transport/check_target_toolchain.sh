#!/usr/bin/env bash
# Transport benchmark harness, not a ModPorter migration rule.
set -euo pipefail
if (( $# != 3 )); then
  echo "usage: $0 FORGE_40_1_20_MDK.zip JAVA_17_HOME WRITABLE_CACHE" >&2
  exit 64
fi
forge_mdk=$1
java_home=$2
cache=$3
test -f "$forge_mdk"
test -x "$java_home/bin/java"
test -d "$cache"
test -w "$cache"
sha256=$(sha256sum -- "$forge_mdk")
test "${sha256%% *}" = cb1443284850066da58cbd2162259eb59d64702e00832467ff7e48ba9cc1c93b
printf '%s\n' "forge_mdk_sha256=${sha256%% *}"
v=$("$java_home/bin/java" -version 2>&1)
printf '%s\n' "$v"
grep -Eq 'version "17[.]' <<< "$v"
unzip -p "$forge_mdk" gradle/wrapper/gradle-wrapper.properties | grep 'gradle-7.4-bin.zip'
available_k=$(df -Pk -- "$cache" | awk 'NR==2{ print $4 }')
[[ "$available_k" =~ ^[0-9]+$ ]]
printf 'available_cache_kib=%s\n' "$available_k"
# The compressed Gradle distribution alone exceeds 100 MiB for this generation.
# This lower bound rejects impossible cold caches before downloads; it is not
# a claim that 100 MiB suffices for installing or running Forge.
if (( available_k < 102400 )); then
  echo "cold-cache-preflight=BLOCKED; verified Gradle installation not supplied and free space below the compressed-distribution lower bound"
  exit 75
fi
echo "cold-cache-preflight=MANUAL_NEXT; no build or runtime executed"
