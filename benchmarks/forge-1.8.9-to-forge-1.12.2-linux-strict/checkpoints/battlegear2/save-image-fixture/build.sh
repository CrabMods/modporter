#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA8_BIN:?Set JAVA8_BIN to the JDK 8 bin directory}"
: "${FORGE_MCP_ABI:?Set FORGE_MCP_ABI to the local Forge 2859 named ABI jar}"
: "${FORGE_DEPS:?Set FORGE_DEPS to the official compile dependency classpath}"
: "${FART_JAR:?Set FART_JAR to authentic AutoRenamingTool 2.0.4}"
: "${MCP_TO_SRG:?Set MCP_TO_SRG to full snapshot 20171003 to SRG mappings}"
mkdir -p build/classes
"$JAVA8_BIN/javac" -source 1.8 -target 1.8 -cp "$FORGE_MCP_ABI:$FORGE_DEPS" -d build/classes fixtures/NativeBattleSaveImageFixture.java src/mods/battlegear2/api/core/{NativeLegacyBattleInventory.java,NativeThreeLoadouts.java}
"$JAVA8_BIN/jar" cf build/fixture-named.jar -C build/classes .
"$JAVA8_BIN/java" -jar "$FART_JAR" --input build/fixture-named.jar --output build/fixture-srg.jar --map "$MCP_TO_SRG" --lib "$FORGE_MCP_ABI" --threads 1 --disable-abstract-param
