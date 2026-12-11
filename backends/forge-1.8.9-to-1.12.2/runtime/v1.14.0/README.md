# Forge 1.12.2 legacy runtime 1.14.0

Adds the opt-in old attached ItemStack NBT-equality capability. It leaves all inherited
implementation classes byte-for-byte equivalent to 1.13.0, with new version metadata
and one new helper. The strict archive SHA-256 is
`2e0694d9bffa2c3b86cd677e748337148d53ec2c568199230d849735c87e758f`.

Use the same exact local official Forge 2859 server named SDK, fixed MCP named-to-SRG map,
ASM 5.2 and Temurin 8u514-b01 as the existing v1.13.0 build. Run:
`python3 build.py --java-home <jdk> --sdk <named-sdk> --mappings <map> --asm <asm> --output <new-jar>`.
The recipe verifies the inputs/output and never overwrites a pre-existing file.
This source directory does not distribute the SDK or a binary runtime.
