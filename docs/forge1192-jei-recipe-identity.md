# Forge 1.18.2 → 1.19.2 • JEI category identity

`forge-typed-jei-closed-recipe-identity` is an opt-in ordinary Analyze/Port rule.
It does not turn the retired-override *review* into permission to edit arbitrary annotations.

## Why a method, not a constant

JEI 9.7.0.195 implements `IRecipeCategory<T>.getRecipeType()` by constructing a new
`RecipeType<T>` on **every** call with the receiver's `getUid()`, then `getRecipeClass()`.
The 11.81.0.1103 API makes that method abstract. Both verified constructors store
the two arguments unchanged. A static constant, memoized object or rewritten
getter can change identity, exceptions, null behavior, timing or side effects.

The rule retains both public getters and their bodies. It removes only exact
`java.lang.Override` source markers on those two formerly overriding methods
and adds the fresh construction. A closed top-level final category must have a
concrete payload type, only the stock category interface, no other base, and an
already valid `IRecipeLayoutBuilder, T, IFocusGroup` callback. The legacy
`IIngredients` layout, open categories, getter overloads, raw tokens, user-owned
identity implementations and inherited class hierarchies are outside this proof.

The complete original main Java graph is attributed with javac before proposing
edits. The complete target graph, including untouched callers, must attribute;
the generated method must resolve to the retained getters in order and the exact
external constructor. Recorded invocation bindings in retained category code
must still match. A caller using a now-absent method through the old interface is
not silently edited. One failure withholds all identity edits across files.
Sources and operands are rechecked before the existing atomic commit. Mixed
or generated source roots are unsupported. Other optional rules require their
own proofs; the identity rule does not migrate GUI slots, focus routing or icons.

## Exact operands

Run `python3 scripts/forge1192_prepare_player_interaction_roles.py --profile jei-identity`
with `--old-base`, `--target-base`, `--old-named`, `--output`, and the documented
official target mapping inputs (or matching `--target-cached-named`), plus:

* `--old-jei`: publisher `mezz.jei:jei-1.18.2:9.7.0.195`.
* `--target-jei`: publisher `mezz.jei:jei-1.19.2-common-api:11.81.0.1103`.
* `--old-dfu` 4.1.27, `--target-dfu` 5.0.28 and `--brigadier` 1.0.18.

The two manifests are compiler projections, not runtime SDKs. Each contains
the exact named ResourceLocation owner set, original platform roles, JEI,
DFU and Brigadier, in order. No API is synthesized or substituted for a
different release. On the exact experimental Forge route, supply JVM property
`modporter.forge1182.jeiRecipeIdentityEvidence` with tab-separated values:
old manifest SHA-256, physical absolute old manifest path, target manifest
SHA-256, physical absolute target manifest path. It is absent by default.
Focused tests take `modporter.test.jeiIdentityOldManifest` and
`modporter.test.jeiIdentityTargetManifest`.

## Verification boundary

Two independent categories (String and Integer, exact and wildcard tokens)
compiled with both authentic compiler profiles. The same caller binary compiled
against the old classes exercised interface and concrete invocations against
both sides. 1,280 ordered rows matched, including first/second getter failures,
null values, key changes, fresh identity and continuation of the focus callback.
This is a JVM API-contract check, not GUI rendering, JEI plugin discovery,
a complete mod build or game acceptance.

