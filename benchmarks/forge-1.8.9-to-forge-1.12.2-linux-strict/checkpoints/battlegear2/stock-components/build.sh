#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA8_BIN:?Path to authentic Java 8 bin directory}"
: "${FORGE_MCP_ABI:?Path to locally provisioned authentic Forge2859 named ABI}"
: "${FORGE_NESTED_ABI:?Path to local matching native InnerClasses metadata overlay}"
: "${FORGE_DEPS:?Official compile dependency classpath}"
: "${FART_JAR:?Path to authentic FART 2.0.4}"
: "${MCP_TO_SRG:?Full snapshot 20171003-to-SRG map}"
cpbase="$FORGE_MCP_ABI:$FORGE_DEPS"
mkdir -p build/units build/arrow build/weight
"$JAVA8_BIN/javac" -source 1.8 -target 1.8 -cp "$cpbase" -d build/units src/mods/battlegear2/{enchantments/NativeLegacyEnchantmentImage.java,packet/NativePacketDispatch.java} fixtures/{NativeLegacyEnchantmentImageFixture,NativePacketDispatchFixture}.java
for c in NativeLegacyEnchantmentImageFixture NativePacketDispatchFixture; do
  "$JAVA8_BIN/java" -Xverify:all -cp "build/units:$cpbase" "com.modporter.fixture.bg2.$c"
done
"$JAVA8_BIN/javac" -source 1.8 -target 1.8 -cp "$FORGE_NESTED_ABI:$cpbase" -d build/arrow src/mods/battlegear2/items/arrows/LegacyArrowLaunch.java fixtures/NativeVanillaArrowLaunchFixture.java
"$JAVA8_BIN/javac" -source 1.8 -target 1.8 -cp "$FORGE_NESTED_ABI:$cpbase" -d build/weight fixtures/NativeEnchantmentWeightFixture.java
for c in arrow weight; do
  "$JAVA8_BIN/jar" cf "build/$c-named.jar" -C "build/$c" .
  "$JAVA8_BIN/java" -jar "$FART_JAR" --input "build/$c-named.jar" --output "build/$c-srg.jar" --map "$MCP_TO_SRG" --lib "$FORGE_MCP_ABI" --threads 1 --disable-abstract-param
done
