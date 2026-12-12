# Stock JEI item groups: lookup and presentation

This opt-in member of the Forge 1.18.2 to 1.19.2 named-source pass pairs JEI 9.7.0.195 with 11.81.0.1103. It does not widen the default pass. It needs [the live recipe-list profile](forge1192-stock-jei-live-list.md) and its entire category, drawable, catalyst and classpath contract. Add the JVM property `modporter.forge1182.stockJeiItemLayoutEvidence`. Its value is the lowercase SHA-256 below, a literal tab, then the canonical absolute path of the **built target runtime**. A missing, stale, linked or wrong-size file is not accepted.

## What is preserved

In the old API a category can supply a list for recipe searches without putting every member on the page. In particular, an explicit display output need not be the first indexed output. Combining these into a naïve sequence of visible slots loses searchable ingredients. The rule retains the author’s collection code, including stack order, tags and the timing of the explicit output expression. It binds both source and edited target declarations before publishing.

* Each element supplied through stock item `setInputs` or `setOutputs` becomes its own row, not another alternative in a single row. Search omits a null entry; display still consumes the corresponding position and keeps the empty hit area.
* The admitted group starts with a fixed input. Further inputs are either a contiguous increasing series or the checked zero-based counter loop. Assignment precedes a separate output slot and one direct fresh stack. The first fixed index can be nonzero. Inputs that do not fit remain searchable.
* The pinned stock supplier ignores a custom renderer and reports 16 by 16. The display builder honors its 18 by 18 dimensions. The bridge uses this difference at the first unconditional input to avoid running the display tail when indexing. Other geometries are outside the contract. The slotted widget preserves the one-pixel inset, overlap order and stock renderer, and does not replace JEI's global renderer.
* Slot reuse, unknown counters, reassignment, layout/row escapes, callable references to retired callbacks, additional consumers of view order, and unbound owners are outside this profile. It is not a general custom ingredient, transfer-handler, third-party builder or interactive screen migration.

## Shared runtime

Use `scripts/forge1192-legacy-predicate-runtime.py build --family jei` with JDK 17, the admitted Forge 43.5.0 named SDK and mapping, ForgeAutoRenamingTool, and `compat/legacy-jei-runtime/src/main/java/com/modporter/compat/forge1192/jei/LegacyItemLayout.java` under the backend. The ordered compile manifest contains the rest of the stock SDK classpath followed by JEI common and Forge APIs, one SHA-256, tab and physical path per line; it excludes any consumer's other dependencies. Use the script's `build --help` for argument names.

The expected 0.1.0 runtime is 7,928 bytes, SHA-256 `81c8543ce4c5e6a0e26266bdb84219b1dfe883eeebbc78892118bd939d874604`. Include it on the target compile path. Run `package --family jei` on each release consumer and `audit` with one `--consumer` per packaged artifact. The nested bytes must agree, not only the coordinate. Do not copy the runtime source into a consumer. The bridge is only referenced by the client category; it adds no global initializer or replacement JEI registration.

An accepted source report is not proof of a release build, optional-mod loading, or rendered GUI. Validate the packaged consumer against the exact game classpath. Independently compare indexed inputs and outputs, visible rows, empty positions, tags, hit bounds and the category catalyst. Client rendering and interaction still require client testing.
