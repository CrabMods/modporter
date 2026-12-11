# Forge 1.18.2 → 1.19.2: native bucket volume constant

The optional rule migrates genuine `FluidAttributes.BUCKET_VOLUME` uses to the exact native `FluidType.BUCKET_VOLUME`. Both operands must expose the released public static final `int` compile-time constant with value 1000. It handles direct type-qualified names, their explicit imports, and the explicit static field import. Before committing, it re-attributes every authorized site in the full prospective target source tree.

Use the reviewed Forge 40.2 and 43.5 physical compiler manifests, in their existing level-role order (the level, optional named projections, then the native SDK/library entries). Each manifest entry is the artifact SHA-256 followed by a literal tab and an absolute physical JAR path.

Supply `-Dmodporter.forge1182.fluidBucketVolumeEvidence=<old-manifest-sha256>\t<old-manifest-path>\t<target-manifest-sha256>\t<target-manifest-path>` as one JVM argument with literal tabs. Run ordinary `port --experimental` on the exact Forge route; dry-run and other opted-in proof scopes remain available.

A value-qualified access such as `supplier().BUCKET_VOLUME` still evaluates the receiver before returning the inlined integer. The rule never erases that evaluation. It also refuses wildcard imports, mixed legacy `FluidAttributes` APIs, unsupported or unused imports, and prospective binding conflicts. It does not migrate old attribute builders, fluid properties or capabilities. No standalone mod, GUI, or fluid-simulation parity is implied.
