# Pure FML owner migrations (Forge 1.16.5 to 1.18.2)

These are explicit, experimental Java source contracts. They neither launch Minecraft nor certify a full mod build. There is no app-name, package-name or project-ID allowlist.

| Profile | Supported source role |
| --- | --- |
| `forge-native-java-effective-side-predicate-v1` | The type-qualified stock `EffectiveSide.get().isClient()` or `.isServer()`; only the class owner moves. No receiver evaluation, name-based side guesses, parent group traversal, escaped side, thread-group rewrite, or extra read. |
| `forge-native-java-logical-threads-v1` | In addition to the predicates, direct `==` and `!=` against the stock type-qualified `LogicalSide.CLIENT` or `LogicalSide.SERVER` in either order, and immediate `SidedThreadGroups.CLIENT/SERVER.newThread(() -> ...).start();` statements. No group or thread alias, passed-in runnable, method reference, or delayed start. Parent groups are not consulted to infer the side. |
| `forge-native-java-logical-relay-v1` | Alongside ordinary side predicates, direct `return EffectiveSide.get();` as the sole statement of a public static no-argument method returning exactly the same stock `LogicalSide` in a public, non-generic top-level class. The method owner, name, JVM descriptor and enum order are checked on both sides. No cached value, alias, wider return type, or method reference. |
| `forge-native-java-mod-bus-marker-v1` | A public final top-level data event directly extending stock `Event`, directly and solely implementing stock `IModBusEvent`, with a public zero-argument constructor. No custom methods, annotations, nested classes, extra interfaces, or marker use outside the declaration. Registration and dispatch stay where they were. |
| `forge-native-java-fml-lifecycle-v1` | The predicate and mod-bus marker contracts together. A shared attributed source and target universe covers both owners, including a single file containing both. The entire edit group is accepted or held together. |
| `forge-native-java-config-listener-v1` | A directly subscribed private base configuration listener guarded by an exact stock mod-ID read. No callback escape, spec migration or altered registration. |
| `forge-native-java-config-context-v1` | Verify the exact mod annotation, Java language context and event-bus owner in a private guarded configuration callback. |
| `forge-native-java-config-declarations-v1` | Specialize only a closed fresh native configuration graph, preserving public constructor arguments. |
| `forge-native-java-config-package-v1` | Bind one JavaFML descriptor and its language-only pack to the registered configuration graph. |

## Reproduce

Use a JDK 17 runtime for the CLI. Prepare a UTF-8, LF-delimited marker; each path must be absolute, physical and canonical. The first line names the profile. The next two lines name the original Forge universal JAR and the target FMLCore JAR, in that order. For the event or combined lifecycle profile, append the source and target EventBus JARs, in that order. Do not add the named Minecraft SDK or any extra class path entries to this file.

```sh
printf '%s\n' forge-native-java-fml-lifecycle-v1 \
  "$FORGE_UNIVERSAL" "$FMLCORE" "$EVENTBUS4" "$EVENTBUS5" > fml.inputs
modporter analyze --experimental --from forge@1.16.5 --to forge@1.18.2 \
  --src "$PROJECT" --route-rule-inputs "$PWD/fml.inputs" --rule-report analyze.json
modporter port --experimental --from forge@1.16.5 --to forge@1.18.2 \
  --src "$PROJECT" --out "$OUT" --route-rule-inputs "$PWD/fml.inputs" --rule-report port.json
```

Use a fresh output directory outside the source. The CLI copies the source before the pass runs. On a held or failed FML contract the copied Java preimages remain unchanged. Reapplying the same profile to a closed target cohort emits no Java edits.

### Component identity

All coordinates use the `net.minecraftforge` group. The verifier rejects altered, reordered, indirect or multi-release components.

| Coordinate | SHA-256 |
| --- | --- |
| `forge:1.16.5-36.2.31:universal` | `03c6e60ddf0e8e340af61ba744677533438c3ac2b314d76ac1cec0eb9f2c5a26` |
| `forge:1.16.5-36.2.34:universal` | `56d2b1501c74638f07162904e61b6bdd5312f27a3ad1f1f72d40b3818ce08ed7` |
| `fmlcore:1.18.2-40.3.0` | `153b749d275030f791f6293120f58c7ac24daf58f216cb31a4a52da335600b69` |
| `eventbus:4.0.0` | `8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e` |
| `eventbus:5.0.3` | `81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9` |

Only the logical threads profile additionally accepts the three source universals below. Their four participating FML classes are byte-identical to those in 36.2.31. The complete JAR hashes are pinned separately: matching names or a matching class subset are insufficient.

| Additional logical thread source | SHA-256 |
| --- | --- |
| `forge:1.16.5-36.1.0:universal` | `a546924565033325830fd0a2f6f79ab5f811624fb9e39e1033f49a69b5ca3b17` |
| `forge:1.16.5-36.2.20:universal` | `d131b84beeb928e02e198b5c03d5bf9d2408af971d9aeda9ec93a8ca05682f47` |
| `forge:1.16.5-36.2.33:universal` | `2c7039052de2a902360ab1372e3ce971533017ac0bfa8a4d91c16b62109f00ed` |

### Evidence boundary

The project must have a single conventional production tree under `src/main/java`. Both javac runs disable implicit sources and annotation processing. The source uses release 8; the emitted source uses release 17. A complete FML binding and an independently negative Minecraft owner inventory are required before a named Minecraft check can be marked not applicable. Without that proof, missing named inputs remain blocking. Supplying named inputs always retains the normal checks. A prior blocking result prevents publication. Direct JDK class-name lookups and references to those lookup methods are held across the cohort because a computed name may still point at the old owner. The logical-thread profile also holds JDK thread-group access or traversal across source files: even silently converting a group to text can expose its changed implementation name. The marker and lifecycle profiles hold JDK interface-list inspection for the same reason. These are static javac symbol checks, not runtime class loading. No reflective adapter is emitted. Selection does not change the default route, which remains experimental.

Fixtures requiring native components read JVM properties in the test process. For `Forge1165EffectiveSideTest`, set `modporter.effectiveSide.old` and `modporter.effectiveSide.target`. For `Forge1165ModBusEventTest` and `Forge1165FmlLifecycleTest`, set `modporter.modBus.old`, `modporter.modBus.target`, `modporter.modBus.oldBus` and `modporter.modBus.targetBus`. A skipped or aborted fixture does not constitute a pass. Check the registration and event-type rejection with `-Deventbus.checkTypesOnDispatch=true` when replaying native EventBus behavior; that check is disabled by default.

This scope does not cover mixed Minecraft sources, generated sources, multi-project dependencies, mixins, arbitrary reflection, dispatch migration, or game/client behavior. A marker is not a conversion between the mod bus and gameplay bus.

### Logical thread replay

Use the same two component paths as the side predicate profile. The original predicate and lifecycle profiles remain narrower; neither opts into new thread factories. Only a factory owner or reader owner is replaced. The original comparison, branch polarity, callback body, and immediate `start()` stay in place.

Run `Forge1165LogicalThreadsTest` with the side predicate properties above. For `Forge1165LogicalThreadNativeTest`, also pass `modporter.effectiveSide.otherOld` for another distinct supported Forge universal and `modporter.effectiveSide.jdk8Home` for the JDK 8 directory, using a JDK 17 test JVM. The fixture uses both actual source JARs and the normal route to produce the same two Java files. Only the independent observer adapts its own import. Each JDK compiles with `-Xlint:all -Werror`. The matrix covers 96 distinct rows: six caller groups, two daemon states, two priorities and both destinations on two successive launches. It checks actual group identity, branch results, caller and worker separation, callback frequency, inherited state and restoration of the caller’s state. It does not exercise arbitrary thread pools, the Minecraft scheduler or the physical game side.

For `Forge1165LogicalThreadPinTest`, set `modporter.effectiveSide.36.1.0`, `modporter.effectiveSide.36.2.20`, `modporter.effectiveSide.36.2.33` and `modporter.effectiveSide.target`. It checks each release as a logical-thread input and rejects its use as a target or as a source for the original predicate profile.

### Logical relay replay

Use the same two JARs and JVM properties as the predicate profile. Run `Forge1165LogicalRelayTest` with the original supported universal and FMLCore. This opt-in admits a public ABI boundary only when the caller still receives the same native enum from the same direct read. It does not rewrite the rest of the caller, a field initializer, delayed callback, service discovery or monitoring code. The predicate, lifecycle and logical-thread profiles keep their own rules.

### Joint language and source publication

When an FML profile also encounters a pack already eligible for the route's language-only format migration, the normal language pass prepares the change. It defers reporting that edit to the FML outcome gate under its original rule ID, `forge-language-pack-format`. A rejected source cohort leaves the input pack format unchanged. A rejected resource root also blocks the FML edit. On success, the language JSON files are not rewritten.

The gate checks the full Java inventory, native role inputs, language file membership and content, and expected metadata before replacing either output and again before releasing backups. This is a rollback transaction, not simultaneous visibility across files, protection against a crash, or a guarantee about unrelated passes. If a replaced file is subsequently edited by someone else, rollback keeps that edit and reports where it retained the original backup. The normal non-FML resource path is unchanged.

Use the two effective-side properties above for `Forge1165FmlLanguageStageTest`. It includes a failing second move, a late translation edit, and a same-inode Java edit. `Forge1165ToForge1182RouteTest` also expects the real separate NeoForge backend at runtime; a root-only thin JAR does not supply all three providers.

### Configuration callback replay

Use `forge-native-java-config-listener-v1` with the two ordered FML/EventBus pairs used by the mod-bus marker profile, followed by the stock Forge **40.3.0 universal**. The last input owns the configuration event; FMLCore alone does not. The two source components remain a 36.2.31 or 36.2.34 Forge universal and EventBus 4.0.0. The target uses FMLCore 40.3.0, EventBus 5.0.3 and the 40.3.0 Forge universal, not a substitute for a named Minecraft SDK.

This contract is limited to a private, non-overloaded instance callback taking exactly `ModConfig.ModConfigEvent`, subscribed once by a direct `bus.addListener(this::callback)` statement on a constructor's exact `IEventBus` parameter. Its single guard must read `event.getConfig().getModId().equals(key)` where `key` is a final string field of the same class. Only the event parameter's type token changes. The event may not escape the guard. The registration, filter, and existing actions remain in place.

The caller must supply the stock mod event bus. This does not prove arbitrary bus implementations, migrate the surrounding setup, custom event subclasses, annotated or public handlers, config schemas, networking or any game effect. It does not admit the chained event-bus factory as a receiver; use the distinct active-context profile below. The supplied native event, bus and configuration producers are pinned and rechecked on both sides. Run `Forge1165ConfigListenerTest` with the four mod-bus properties and `modporter.modBus.targetForge` set to the target universal. A plain JVM without Forge launch transformations is not a valid event-dispatch oracle.

### Active Java mod context

Use `forge-native-java-config-context-v1` when the owner subscribes through the stock Java language context rather than an injected bus. The marker takes the same five inputs as the configuration callback profile, then `javafmllanguage-1.18.2-40.3.0.jar`. The old universal defines the language types itself. No substitute jars or manifest-discovered producers are accepted.

The owner must be a concrete public top-level class carrying the native mod annotation and one public no-argument constructor. The registration must be a direct statement using the type-qualified `FMLJavaModLoadingContext.get().getModEventBus().addListener(this::handler)`. The registered ID must match the compile-time value of the same class's static final guard field. The rule still changes only the private handler's base event type; other registrations, guard, ordered effects, and declarations remain byte-preserved. Local aliases, evaluated static receivers, lookup, callback escape and unverified producers hold the cohort.

A closed spec cohort may append these **three complete, ordered source/target pairs** to the six inputs: NightConfig core 3.6.3 / 3.6.4, Commons Lang 3.5 / 3.12.0, Guava 21.0 / 31.0.1-jre. Without the tail no extra dependencies are visible. Each is identity- and digest-checked through commit. This allows attribution of existing config declarations. It does not modify those declarations, suppress author diagnostics, authorize unknown libraries, or assert file-watcher timing or game effects.

For `Forge1165ConfigContextTest`, keep the configuration callback properties and add `modporter.modBus.targetLanguage`; the optional pairs use the same prefix with `oldCore`, `newCore`, `oldLang`, `newLang`, `oldGuava`, `newGuava`. Run native behavior under real transformed Forge launchers. Compare the original and ported listeners, preserved peer bytes, config values and all observed events separately from the clean-log gate.

### Stock configuration declarations

Use `forge-native-java-config-declarations-v1` with the six active-context inputs and **all three** library pairs in the order above. This is an additional opt-in, not a change to either listener profile. Unrelated projects stay on their original paths.

A fresh `new ForgeConfigSpec.Builder().configure(C::new)` in a static block can supply the stock fallback `"No comment"` explicitly. Only literal empty String comments on that exact native overload are specialized. Public constructors must still forward `""` for other callers, including subclasses that observe the original argument. Do not replace all empty strings, wrap the builder, or disable logging. The rule generates a private overload per member class; nested first-argument builder edges carry the same value. It retains the public descriptors, field assignment order, existing nonempty labels, defaults, validation and builder identity.

A single unit must own each closed declaration graph. Entry points and linked constructors are rebound on both JDKs. The proof rejects aliases, externally selected entry builders, ambiguous constructor references, cycles, unreachable constructors, bypass allocations in the same unit, lookup and stack-observation sites. A context listener in another unit can be migrated in the same transaction; a mixed edit in one file is held. This does not establish compatibility with an unmodeled external inspector of private members, a different launcher or arbitrary log observers.

Use `Forge1165ConfigDeclarationTest` with the same twelve `modporter.modBus` properties as the full context suite. Verify stock declarations under the actual Forge launchers and separately compile a consumer that overrides `Builder.comment(String)`; the consumer must receive exactly its original arguments. Read the real typed configuration and comments back, and keep file watcher or close notifications as separate obligations. A clean configuration log is not a game or UI result.

### JavaFML configuration package

Use `forge-native-java-config-package-v1` with all twelve inputs of the declaration profile. This separate opt-in binds the actual JavaFML descriptor and language namespace to one annotated entry constructor, its active-context listener and a closed stock configuration graph. Every builder root must supply a distinct public static final specification registered directly in the entry constructor, once per configuration slot. Fields and registrations are rebound on both JDKs.

Only literal single-owner JavaFML metadata compatible with both loader majors is admitted. Dependencies, placeholders, unproved registration graphs, duplicate keys, extra resource roles and mixed namespaces are held. The language-only pack must use the simple description and numeric format shape. Updating the single format character from `6` to `8` retains all other bytes. This says nothing about rendering, translated display or the compatibility of model, world or script resources.

Use `Forge1165ConfigPackageTest` with the declaration suite properties. Check Analyze, Port and an unchanged rerun. In a real target launcher, read the descriptor back from the loaded owner, compare every resource through the owning file and compare typed configuration and comment snapshots with both original Forge versions. Watcher delivery around unload is asynchronous; never inject an artificial reload to force a particular count.
