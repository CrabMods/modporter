# A typed pack-format split for a class-loader-only mod

This is one **resource metadata** rule on the experimental Forge 1.18.2 to
Forge 1.19.2 route. It does not port a mixin, produce a reference map, edit
a manifest, declare a compatible Java implementation or guarantee a world
will load. Other gates, including the target compiler, loader, dependent
mods, world content and dimension checks, remain mandatory.

## Activation

Use the normal Analyze and Port commands with the JVM property
`modporter.forge1182.bootstrapMixinPackEvidence` set to six UTF-8 fields
separated by actual tabs, not the two characters backslash and t:

1. Reviewed original release JAR SHA-256, lowercase hex.
2. Its canonical, absolute external path.
3. Reviewed pristine resource-only JAR SHA-256.
4. Its canonical, absolute external path.
5. Reviewed source build.gradle SHA-256.
6. Reviewed gradle.properties SHA-256, or a dash if absent.

Keep the evidence outside both source and output and independent of the
project's own files. The profile is exclusive of other
`modporter.forge1182.*` switches. Missing or changed pins, ambiguous
owners, a different format pair or unknown payloads are not reasons to
fall back to a bare pack-format replacement.

The reviewer must independently approve both JARs, the source-to-release
association and the actual packaging layout, including build script and
plugin behavior. Neither a checksum nor checking the conventional Gradle
declarations proves what arbitrary Groovy or untrusted plugins will do.
Do not invoke a mod's buildscript merely to inspect a pack.

## Reproduce the projection

Use the trusted Java-plugin-only Gradle projection in
[the generated-resource instructions](forge1192-generated-block-pack.md).
Copy only the input tree `src/main/resources`. Leave `src/generated`
absent: the conventional Gradle declaration for that optional root is
present but there is no generated content in this profile. Check duplicate
policy, root order, actual processResources outputs and the resource-only
archive. Reproduce the projection again after migration. Do not introduce
classes, MixinConfigs or a generated refmap into the projection.

A qualifying main resource root contains only:

- `pack.mcmeta` with one pack, a description string, the decimal token 8
  and an optional string comment inside the pack;
- one implicit javafml `META-INF/mods.toml`, without a logo;
- one root `mixins.<mod-id>.json` for a single required client mixin,
  no common mixins, custom plugins, extra settings or other resources.

All three files must match the reviewed release and pristine projection
byte-for-byte. The release must declare the same MixinConfigs entry and
supply the corresponding compiled mixin and generated historical refmap.
The bounded profile checks annotation owner and selector on the existing
class without executing it. It recognizes one no-argument primitive getter
selector and one Minecraft owner, with identical mappings and searge tables
and a matching SRG owner and descriptor. This structural check is **not**
a validation of injection success, injection point, source implementation,
or the name of any method on the target game.

No assets or data files are admitted. No old reference map is copied into
the project. Release bytecode stays external. The single metadata splice
retains the surrounding bytes, uses base and client format 9 and data format
10, and validates the parsed object before publication. A prior incomplete
pass prevents publication. The staged output should be read through actual
file and path pack implementations, not merely parsed as JSON.

For a full migration separately regenerate and verify the target refmap,
check the target loader's version ranges, build and install both sides, and
validate the original client behavior. This rule alone cannot authorize any
of those operations or establish their success.
