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

## Optional linkage gate for a target return injector

The six-field form above remains **resource only**. For an additional
cross-check, use the same property with **fourteen** tab-delimited fields:

1. The literal `return-v1`.
2. The six original fields, in their original order.
3. SHA-256 of the input mixin Java file, before processing.
4. SHA-256 and absolute path of the new named class, two fields.
5. SHA-256 and absolute path of the newly produced target refmap, two fields.
6. SHA-256 and absolute path of the target MCP-to-SRG graph, two fields.

An incomplete `return-v1` request is refused. It never falls back to
the resource-only case. Keep the class, map and graph canonical, distinct
and outside the project. Use the class's own slash-separated package
layout and the refmap name from the mixin configuration.

Use a trusted isolated build on JDK 17 with the actual target Forge SDK.
Obtain the official-mapping `createMcpToSrg` output from ForgeGradle,
not the raw obfuscated-to-SRG MCP input. With Mixin 0.8.5, put the
reviewed processor classifier on the processor path and the ordinary
annotations on the compile class path. Activate its injection and target
processors with `-AmappingTypes=tsrg`, `-AreobfTsrgFile=<graph>` and
`-AoutRefMapFile=<external-refmap>`. Start with empty output folders;
a file left behind by failed compilation is **not** successful evidence.
Use only actual compiler outputs from an operator-reviewed source closure,
and verify the source, command, SDK, tool, dependency and output hashes
independently. Do not execute third-party build logic to perform this check.

The accepted addition is deliberately narrow: a single public class with
explicit imports, one private, non-static callback returning void, and
one literal, cancellable `@Inject` at `RETURN` on a no-argument primitive
getter. Both class files must agree with the supplied Java declaration on
owner, handler name, descriptor, boxed callback return type and injection
annotations. The new reference map must select exactly the method named
by the pinned target TSRG2 row; the old SRG number is not a substitute.
The rule neither loads the class nor runs an annotation processor itself.
Byte comparisons do not prove compiler provenance, callback body equivalence,
or that an injection was applied in a live game.

The rule id is `forge-mixin-return-typed-pack`. Its only write is the
same metadata edit as above; it publishes no binary or refmap. A whole
project still requires independent compilation, reobfuscation, archive
inspection and native client validation.
