#!/usr/bin/env bash
# Usage: bash verify-dust-payload.sh JDK_BIN MODERN_TSV TARGET_TSV NEW_OUTPUT_DIR
set -euo pipefail
[[ $# == 4 ]] || { echo 'Expected JDK_BIN MODERN_TSV TARGET_TSV NEW_OUTPUT_DIR' >&2; exit 2; }
j=$1 modern=$2 target=$3 dest=$4
here=$(cd -- "$(dirname -- "$0")" && pwd)
mkcp() {
    local seen=0 expected=$2 pin path raw
    while IFS=$'\t' read -r pin path; do
        [[ $pin =~ ^[0-9a-f]{64}$ && $path = /* && -f $path ]] || exit 1
        if (( seen == 0 )); then [[ $pin = "$expected" ]] || exit 1; else printf ':'; fi
        raw=$(sha256sum -- "$path"); [[ "${raw%% *}" = "$pin" ]] || exit 1
        printf '%s' "$path"
        seen=$((seen+1))
    done < "$1"
    (( seen > 1 ))
}
m=$(mkcp "$modern" cba463381db0c98d6da71ab879c8eee4e66146cb1af5449cf1525f159f56bba2)
t=$(mkcp "$target" 17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b)
grep -q $'^cac9f22f83a7aa33eebda73c16ff5261e3cb4911b6bafcf4c79ea486099d0c9a\t' "$modern"
mkdir -- "$dest"
dest=$(cd -- "$dest" && pwd)
mkdir -- "$dest/modern" "$dest/target"
sed -e 's/VECTOR/org.joml.Vector3f/g' -e 's/\.NET(/.m_7711_(/g' -e 's/\.COLOR(/.m_252837_(/g' -e 's/\.SCALE(/.m_175813_(/g' -e 's/CODEC_FIELD/f_123657_/g' "$here/DustTrace.java.in" >"$dest/modern/DustTrace.java"
{
    printf 'package witness;\n'
    sed -e 's/VECTOR/com.mojang.math.Vector3f/g' -e 's/\.NET(/.writeToNetwork(/g' -e 's/\.COLOR(/.getColor(/g' -e 's/\.SCALE(/.getScale(/g' -e 's/CODEC_FIELD/CODEC/g' "$here/DustTrace.java.in"
} >"$dest/target/DustTrace.java"
for variant in modern target; do
    if [[ $variant = modern ]]; then cp=$m; main=DustTrace; else cp=$t; main=witness.DustTrace; fi
    dir=$dest/$variant
    "$j/javac" -J-XX:+PerfDisableSharedMem -J-Djava.io.tmpdir="$dest" -Xlint:all -Werror -proc:none -cp "$cp" -d "$dir" "$dir/DustTrace.java"
    (cd "$dir"; "$j/java" -XX:+PerfDisableSharedMem -Djava.io.tmpdir="$dest" -Xmx190m -cp "$dir:$cp" "$main") >"$dir/stdout.raw" 2>"$dir/stderr.raw"
done
cmp -- "$dest/modern/stdout.raw" "$dest/target/stdout.raw"
[[ "$(wc -l <"$dest/modern/stdout.raw")" = 328 ]]
raw=$(sha256sum -- "$dest/modern/stdout.raw"); [[ "${raw%% *}" = f940e5a3eadb66702de88529d7cb9ad7d6022dea25a53473e2ce2473acb82aa6 ]]
printf 'MATCH %s 328\n' "${raw%% *}"
