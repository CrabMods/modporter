#!/usr/bin/env bash
set -euo pipefail
if (( $# != 4 )); then
    printf '%s\n' 'usage: bash verify-profile.sh NEW_OUTPUT_DIR JDK17_HOME MODERN_CLASSPATH_MANIFEST LEGACY_CLASSPATH_MANIFEST' >&2
    exit 2
fi
here=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
root=$(cd -- "$here/../../.." && pwd)
out=$(realpath -m -- "$1")
jdk=$(realpath -e -- "$2")
modern=$(realpath -e -- "$3")
legacy=$(realpath -e -- "$4")
mkdir -- "$out"
mkdir -- "$out/classes"
cp -- "$modern" "$out/modern.cp"
cp -- "$legacy" "$out/old.cp"
"$jdk/bin/javac" --release 17 -Xlint:all -Werror -d "$out/classes" \
    "$root/src/main/java/com/modporter/core/provenance/VerifiedJavaNativeSpans.java" \
    "$root/src/main/java/com/modporter/rules/backport/Forge1192CertifiedDimensionKey.java" \
    "$here/OneKeyProof.java"
"$jdk/bin/java" -cp "$out/classes" OneKeyProof "$out" > "$out/actual.raw.log" 2>&1
sha256sum "$out/actual.raw.log" "$out/certified-output.java.txt"
