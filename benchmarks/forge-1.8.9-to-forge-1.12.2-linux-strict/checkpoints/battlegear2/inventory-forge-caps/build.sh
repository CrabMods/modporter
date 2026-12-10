#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA8_BIN:?Authentic local Java 8 bin path}"
: "${FORGE_MCP_ABI:?Actual Forge2859/MCP20171003 named compile ABI path}"
: "${FORGE_DEPS:?Actual official profile dependency classpath}"
: "${FART_JAR:?Authentic Forge AutoRenamingTool 2.0.4 jar}"
: "${MCP_TO_SRG:?Full matching MCP-to-SRG mapping path}"
classes=src/mods/battlegear2/api/core
common=("$classes"/{InventoryPlayerBattle,InventorySlotType,NativeThreeLoadouts,NativeLegacyBattleInventory,NativeOffhandProjectionScope,BattlePairScrollEvent}.java)
mkdir -p build/bridge build/forgecaps
"$JAVA8_BIN/javac" -source 1.8 -target 1.8 -cp "$FORGE_MCP_ABI:$FORGE_DEPS" -d build/bridge "${common[@]}" fixtures/NativeInventoryBridgeFixture.java
"$JAVA8_BIN/javac" -source 1.8 -target 1.8 -cp "$FORGE_MCP_ABI:$FORGE_DEPS" -d build/forgecaps "${common[@]}" "$classes/NativeBattleInventoryPersistence.java" fixtures/NativeForgeCapsPlayerSaveFixture.java
for c in bridge forgecaps; do
  "$JAVA8_BIN/jar" cf "build/$c-named.jar" -C "build/$c" .
  "$JAVA8_BIN/java" -jar "$FART_JAR" --input "build/$c-named.jar" --output "build/$c-srg.jar" --map "$MCP_TO_SRG" --lib "$FORGE_MCP_ABI" --threads 1 --disable-abstract-param
done
