# Forge 1.12.2 legacy enchantment level runtime (1.13.0)

Rebuild with `build.py --java-home <jdk8u514-b01> --sdk <verified Forge2859 named server SDK> --mappings <verified MCP-to-SRG table> --asm <verified ASM 5.2 jar> --output <new-file>`.
The build verifies the exact SDK, mapping and ASM inputs shared by version 1.12.0.
Expected SHA-256: `d7155f8232f23c17fd8a638672d2c4244985e11c2cdcadc84b7b735d319608ae`.

The runtime adds one Java class and keeps the 20 previous implementation classes
byte-identical. Its Forge mod entry declares 1.13.0. Existing 1.12.0 selectors stay
pinned, and the new selector requires exactly 1.13.0. Do not install both versions.

The native compatibility API reads the first matching legacy numeric enchantment
tag and returns its signed level exactly. It does not inspect the stack count
or target registry, and returns zero for a null stack. This matches the original
reader for old stacks with a nonpositive count that still carry enchantment NBT.
