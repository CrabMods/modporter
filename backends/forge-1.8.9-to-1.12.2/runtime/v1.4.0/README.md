# Opt-in Forge 1.12.2 legacy ray runtime 1.4.0

This standalone source unit builds only the ModPorter runtime. It is not
registered by the normal build and does not activate any port profile. It
reuses the checked-in ModPorter Java files from the sibling `v1.3.0` source unit
and does not take a prebuilt runtime as input or change older artifacts.

Build in Linux with the same pinned Temurin OpenJDK 8u514-b01, Python and
verified official SDK inputs described in [v1.3.0](../v1.3.0/README.md).
From this directory, once that SDK and named-to-SRG mapping have been prepared
locally:

```sh
python3 build.py \
  --java-home "$JAVA8_HOME" \
  --sdk "$OUTPUT_DIR/forge-2859-named-sdk.jar" \
  --mappings "$OUTPUT_DIR/snapshot-20171003-to-srg.tsrg" \
  --asm "$ASM_JAR" \
  --output "$OUTPUT_DIR/forge1122-legacy-runtime-1.4.0.jar"
```

The compiler-only inner-name correction fixes the SDK archive's Java-facing
nested type metadata. Those temporary official SDK bytes are not part of the
runtime archive. The output is 19,654 bytes, with SHA-256
`eef9de2da647f628f2428193382549dadb7378053a8611cc1b8313ba5ccf0785`.
Input and output hashes and exact archive membership are checked.

This helper supports only the verified five-argument stock World ray call
with flags `false, false, true`. It uses the stock world reader with the
v1.3 legacy coordinate guard. Other flag combinations, uncertain virtual
World ray overrides, and conflicting height overrides when that consumer is
selected are explicitly refused. It does not alias any other geometry,
collision or client setup behavior, modify stock World bytecode, or promise
whole-mod parity.
