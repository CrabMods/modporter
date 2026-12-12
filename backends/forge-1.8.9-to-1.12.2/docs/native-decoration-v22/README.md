# Explicit native decoration reads and stock source route

Use the ordinary source layout (src/main/java). Build both supporting artifacts
as described in ../../runtime/dimension-v1.0.0 and ../../runtime/v2.2.0.
Keep an external copy of this catalog directory. Place the exact shared module at:

    m2/com/modporter/forge1122-legacy-runtime/2.2.0/forge1122-legacy-runtime-2.2.0.jar

Use the 14-line selector from the provider-slot README, replacing just the
first line with `forge1122-typed-incremental-decoration-slots-v1`. The second
runtime comes from the separate catalog, not from a caller-supplied extra line.

    modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG" \
      --rule-report "$ANALYZE_REPORT"
    modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
      --src "$SOURCE" --out "$PORT" --offline --no-resolve-deps \
      --route-rule-inputs "$SELECTOR" --port-catalog "$CATALOG" \
      --rule-report "$PORT_REPORT"

This opt-in profile keeps the prior provider, biome-name, coordinate and
stock selectors. The default profile, 2.0, 2.1, and earlier provider route
are unchanged. The catalog binds upstream, module, version, source revision,
package, artifact and immutable evidence. A caller cannot authorize arbitrary
bytes by updating their own hash. This is a source route, not a packaging or
installation action. Add both exact modules to the consumer compile classpath
and install each once in mods. Do not install a different shared module version
or bundle a second copy in a game instance.

The additional sites are old public-final decoration event field reads through
a method parameter. Type reads must compare by identity against a bound
native enum constant. Position reads must feed a proven, closed integer
coordinate snapshot, with the constructor identity checked on both sides.
A same-named author field, ordinal, cast, lambda, supplier, unproven overload
or replaced receiver cannot masquerade as such a site. The resulting calls
are checked again for concrete symbol, descriptor, ABI token, receiver,
consumer and selected spans. No global suppression of access diagnostics
is enabled.

## Native proof fixture

In ../../runtime/v2.2.0/proof, render.py emits the two locked loader-entry
variants for the standalone runtime and two for an externally compiled
sample.Listener. The latter accepts a public boolean decorate(Decorate)
callback and a public String snapshot(DecorateBiomeEvent) returning x/y/z.
The tested generated path used the unedited original listener methods and
integer carrier in a minimal caller, then the actual output of normal Port.

Compile each side with Temurin 8u514 and the corresponding real SDK, plus
Delegate.java. Compile Controller.java once against the old entry and put
that class alone in an ordinary mod JAR in both installations. The loader
must register the listeners from this mod's pre-init. For the target only,
rebind the driver and consumer class files with the four official mappings:

    javac -proc:none -cp "$ASM52" -d "$TOOLS" MapStack.java
    java -cp "$TOOLS:$ASM52" MapStack official.srg "$MAPPED" <all input class files>

Use LaunchWrapper with the standard FML server tweaker delegation in
check.boot.Delegate. The old development loader needs the matching
srg-mcp.srg property and the original 2318 libraries including trove4j 3.0.3.
The target runs the obfuscated 2859 universal with the original Mojang
1.12.2 server and both standalone compatibility modules, never the target
named jar on the game classpath. Disable version checks in the isolated
forge.cfg. Every run writes decoration.obs once; use verify.py on those
existing files for subsequent checks. This does not start MinecraftServer,
save a world, or prove equivalent upstream producer behavior.

The normal generated caller matched all 13,600 oracle lines under true
pre-init ownership on both sides. See the shared runtime README for the
separate getter, placement-position and unaligned producer counterexamples.
A full project may still have other compile errors after a clean Port.
