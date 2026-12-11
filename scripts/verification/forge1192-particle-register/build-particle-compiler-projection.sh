#!/usr/bin/env bash
# Usage: ./build-particle-compiler-projection.sh JDK_BIN FART FORGE_UNIVERSAL AT_LIB AT_CLASSPATH PREPARED_DIR NEW_OUTPUT
set -euo pipefail
if (( $# != 7 )); then echo 'JDK_BIN FART FORGE_UNIVERSAL AT_LIB AT_CLASSPATH PREPARED_DIR NEW_OUTPUT required' >&2; exit 2; fi
jdk=$1 fart=$2 universal=$3 at=$4 atcp=$5 source=$6 out=$7
here=$(cd -- "$(dirname -- "$0")" && pwd)
check() { local got; got=$(sha256sum -- "$2"); [[ "${got%% *}" = "$1" ]] || { echo "Unexpected digest: $2" >&2; exit 1; }; }
check c459a06a0ff995c31335100c84fb018f12b392bb0574b5cf9e448b10f7cb3679 "$fart"
check a3c07e6b33fe8a4b42fdb4841a37e3ffda62797366c7050c481d799d6d35831c "$universal"
check 3225e2a513f658df686fe8b2ae5b4808525851a2c238ce65e38847cc4ffc6441 "$at"
check 68c9dc42bf8d9d85957e86561fbc6b96adbc602f23119be55863f69aa3f83e07 "$source/official-obf-particle-projection.jar"
check edda1026f3b228567dca5a24e13d1488a480b414d78f9e486fdfb14520ec477c "$source/obf-to-official-class-only.tsrg"
mkdir -- "$out"
out=$(cd -- "$out" && pwd)
mkdir -- "$out/classes"
unzip -p "$universal" META-INF/accesstransformer.cfg | grep -Fx 'public net.minecraft.client.particle.ParticleEngine$SpriteParticleRegistration' > "$out/selected-original-at.cfg"
"$jdk/java" -XX:+PerfDisableSharedMem -Djava.io.tmpdir="$out" -Xmx144m -jar "$fart" --input "$source/official-obf-particle-projection.jar" --output "$out/named-no-at.jar" --names "$source/obf-to-official-class-only.tsrg" --threads 1
"$jdk/javac" -J-XX:+PerfDisableSharedMem -J-Djava.io.tmpdir="$out" -proc:none -Xlint:all -Werror -cp "$at:$atcp" -d "$out/classes" "$here/ParticleAccess.java"
"$jdk/java" -XX:+PerfDisableSharedMem -Djava.io.tmpdir="$out" -Xmx128m -cp "$out/classes:$at:$atcp" ParticleAccess "$out/named-no-at.jar" "$out/selected-original-at.cfg" "$out/particle-authenticated-classes.jar"
check c0baecea567643d6068950df41195924655d5cba064572bf02a1f32d5dc82356 "$out/particle-authenticated-classes.jar"
