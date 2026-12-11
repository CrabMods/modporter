# Reviewed stock pack-version argument (Forge backport)

The explicit profile only handles
`DetectedVersion.BUILT_IN.getPackVersion(PackType.CLIENT_RESOURCES)`
and its equivalent `SERVER_DATA` role. It appends the Forge 43.5 native
`.bridgeType` field to that argument. It does not move or replace
the receiver, replace the enum globally, or prescribe a numeric pack
format. The installed version still supplies the correct native value
(for example, stock target data 10 and resources 9).

The original and staged complete Java graphs and all three original
symbols must verify against exact official compiler inputs. Target
compiler proof additionally binds the bridge itself to the native
enum's field and the method to official Mojang JavaBridge. No migration
of arbitrary `WorldVersion` implementations, reflection, dynamic enum
inputs, or `SharedConstants.getCurrentVersion()` follows from this proof.
Existing metadata-provider handling is independent and unchanged.

See [the reviewed biome keys procedure](../forge1192-biome-native-keys/OPS.md)
for the project envelope and manifest. The header is
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_BUILTIN_PACK_VERSION`.
Use projection mode `pack-version` (315 genuine declarations, archive
SHA-256 `53b85b6509253441978fa0330324b93032d4518a78d3814a000de9c3b3b2da23`)
and classpath closer modes `modern-pack-version`/`target-pack-version`.
The target remains the separately produced official Forge 43.5 named
compiler artifact, SHA-256
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.

    python3 verify-builtin-pack-version.py /path/to/java "$MODPORTER_CLASSPATH" \
      /path/to/modern-pack-version.tsv /path/to/target-pack-version.tsv /path/to/new-output

This checks ordinary Port and no-write paths, plus open receiver, dynamic
enum, author source shadow, and staged argument role tampering. Scope
does not include a whole data generator, pack installation, or gameplay.
