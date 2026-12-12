# A checked owner for direct legacy biome dictionary calls

This guard belongs to the experimental Forge 1.18.2 → 1.19.2 route.
It has no default runtime. The operator must separately review, build, install and pin one
common owner, and confirm its license, lifecycle and behavior on the real target.
Never derive approval from an artifact provided by the source project. This repository
does not ship that runtime.

## Invoke the normal pipeline

Pass these properties to the JVM running ordinary Analyze or Port. Use a literal tab, not the two
characters backslash and t. Keep both files outside the source and the destination.

* `modporter.forge1182.originalDictionaryClasspath`: path to the original compiler manifest.
  Each line holds lowercase SHA-256, tab and the absolute path of an original classpath JAR,
  in order. The old trusted Forge role and all source-attribution checks are unchanged.
* `modporter.forge1182.sharedBiomeOwner`: independently approved lowercase SHA-256, tab
  and the canonical absolute path of the target JAR.

Setting only one property does not enable the rule. If both are requested, an invalid target
owner yields a blocking `Verify shared legacy biome owner` refusal. With an admitted owner,
the standalone pass still requires fresh original javac facts before it can change a direct
import. A failed attribution is a refusal, not a successful match. Composite profiles keep
their own validation and transaction boundary. Unsupported source shapes are not generalized.
In particular, a legacy biome-loading event does not turn into a placement or biome-modifier
callback. Inspect skipped shapes, refusals, hidden changes and the actual output diff.

## Narrow target contract

* One physical archive, at most 2,000,000 bytes, at most 1,024 entries, each at most
  512,000 expanded bytes and 8,000,000 expanded bytes in total. Central-directory names,
  sizes, CRCs and contents must agree with the local entries. No nested JARs, folded-name
  aliases, multi-release variants or manifest class path.
* Nonblank UTF-8 `COPYING.LGPL-2.1`, `PROVENANCE.txt` and `META-INF/mods.toml`.
  The last uses a literal, one-key-per-line subset with optional whole-line comments:
  `modLoader="javafml"`, `loaderVersion="[43,44)"`, a license string, then exactly one
  `[[mods]]` entry with `modId="modporter_legacy_biome_1182"` and `version="1.0.0"`.
  Optional string fields: displayName, description and authors. Optional dependency tables
  for that mod: forge `[43.5.0]` or minecraft `[1.19.2]`, once each, with boolean
  `mandatory=true`, ordering NONE and side BOTH. No templates or escaped strings.
* One visible matching JavaFML mod entry with a single public no-argument or
  FMLJavaModLoadingContext constructor and one direct unconditional dictionary init call.
  The relocated API is `com.modporter.compat.forge1182.BiomeDictionary`, including
  Type, BiomeInfo and all 37 historical public Type constants. Required descriptors,
  generic signatures, static/instance roles, varargs and normal return instructions must
  match. Extra public overloads of these API names are out of scope.
* Class-file inspection uses ASM and does not execute the submitted JAR. Explicit
  CONSTANT_Class references outside the bounded platform namespaces must resolve within
  the archive. This is not a complete linker or a proof of executable method semantics.
  A SHA supplied by the caller is not a trusted signing authority. The license and provenance
  files must be reviewed for substance, not merely presence.

The migration only redirects the attributed imports. A successful guard does not imply that
source and target dictionaries behave identically, that two consumers share live registration,
that the runtime was packaged, or that the resulting mod completed world or client acceptance.
Do not use a static tag table as evidence of dynamic registration or subtype propagation.
