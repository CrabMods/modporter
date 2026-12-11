# Forge 1.12.2 legacy runtime 1.15.0

Adds the explicit legacy ItemStack raw item/damage and attached-tag capability.
The audited reproducible artifact SHA-256 is
`a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e`.
The previous v1.14 implementation classes are inherited byte-for-byte. Existing v1.14
consumers do not automatically select the newer library.

From this directory, run `python3 build.py --java-home <jdk> --sdk <named-server-sdk>
--mappings <mcp-to-srg> --asm <asm-5.2> --output <new-jar>` with the exact official
server Forge 2859 named SDK, MCP named-to-SRG map, ASM 5.2 and Temurin 8u514-b01 used
by the v1.14 recipe. The tool verifies exact inputs and result; no SDK bytes or
runtime binary are supplied in this directory.
