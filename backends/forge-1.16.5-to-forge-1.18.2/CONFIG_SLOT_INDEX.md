# Closed configuration index (Forge 1.16.5 to 1.18.2)

Use `forge-native-java-config-slot-index-v1` only for an isolated source
rebuild. A stand-alone slot-record profile deliberately refuses this graph:
mapping a caller alone can change which duplicate configuration entry wins.
This profile owns the whole declaration, value and reader cohort. It is not
a full-mod fallback and does not run by default.

## Contract

* Bind all Java units together with javac, separately for each physical source
  side and again with the target. There is no ambient source path, implicit
  compilation, annotation processor, launcher dependency or project-supplied
  classpath. Require the previous record proof in that same symbol table.
* Bind stock configuration definitions through a fresh builder and constructor
  graph. Each public final static root and corresponding spec must come from
  the same final configured pair. Bind lists through the actual root and
  direct final fields, not by inferring a declaration from its name. Preserve
  public constructor behavior; only the private stock path supplies the
  nonempty canonical comment. A passive Boolean flag carrier is optional.
* Require private static final maps with fresh HashMap storage. The complete
  clear, list iteration, factory, null rejection and compute-if-absent sequence
  is checked. A failing parser must not take a key, and later valid duplicate
  entries must not overwrite it. Preserve list order, case, fallback policy,
  native ID value, slot order and Java 8 decimal acceptance. No reflection,
  runtime dispatcher, rewritten load timing or embedded compatibility JAR.
* Bind a nullable getter for each map: direct entity type or a stack guarded
  by isEmpty before its item can be accessed, followed by the native Forge
  registry name. Rewrite only those three manager imports; rebind the entire
  target graph before writing any file. No cast, method-reference shortcut,
  implicit unregistered key, map escape, alternate getter or empty-stack
  workaround is generated.
* Re-verify the entire source inventory, descriptor and exact producer bytes
  before staging and at publication. One write failure or unexpected producer
  invalidates the whole cohort. Roll back only still-owned postimages; never
  replace concurrent author edits. Mixed old/new inputs are not successful
  replays. Existing single-purpose profile contracts remain independent.

## Input

Supply a UTF-8 marker with the profile on line 1 and one absolute, canonical
JAR path per subsequent line. The path names are not identity. The complete
ordered digest table is in `Forge1165ConfigSlotIndex.archives`.

1. Forge 36.2.31 physical client and server class-only projections, in that
   order. Each uses the official installer processors, side-specific official
   binary patch first, unchanged SRG classes and same-version universal, with
   official 1.16.5 member names. These are **not** a joined ForgeGradle SDK.
2. Forge 40.3.0 official-named 1.18.2 SDK; JSR-305 3.0.2.
3. Old Guava 21.0, Commons Lang 3.5, NightConfig core 3.6.3, DataFixerUpper
   4.0.26, mergetool API 1.0.9.
4. Target Guava 31.0.1-jre, Commons Lang 3.12.0, NightConfig core 3.6.4,
   DataFixerUpper 4.1.27, mergetool API 1.1.3 and FML core 40.3.0.

Use the standard experimental Analyze and Port commands with
`--route-rule-inputs /absolute/path/to/marker`. Do not also supply named API
inputs. For the focused test supply the same marker as the JVM property
`modporter.configSlotIndex.marker`. No world, GUI, game start, external
binary consumer, event registration, network or whole-mod judgment follows
from a successful source rebuild. Artifacts, including the two physical class
projections, must be supplied separately; a publisher URL or a lookalike JAR
does not satisfy the route.
