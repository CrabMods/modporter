# Forge 1.18.2 to 1.19.2: staged JEI category members

The ordinary experimental Analyze/Port profile selected by the JVM property
`modporter.forge1182.namedJeiCategoryEvidence` composes the named resource and
stock sound contracts with three typed JEI member rules. Use the four
tab-separated evidence fields from [the named compiler profile](forge1192-named-resource-contracts.md)
with **both** real JEI compiler roles: 9.7.0.195 on the original side and
11.81.0.1103 common API followed by Forge API on the target. Use the exact
paired CraftTweaker roles only if needed. Existing projection profiles are
unchanged. Selecting overlapping profiles, an unpaired or missing vendor,
a platform source shadow, or a changed input withholds the named transaction.

### Members, not a GUI replacement

* JEI 9 supplies `getRecipeType()` as a default method. JEI 11 requires
  the implementation. The bridge still constructs a fresh RecipeType
  with `this.getUid()`, then `this.getRecipeClass()`. It does not cache,
  inline, change either accessor, or substitute a class inferred from a
  recipe list. Exact JDK Override markers on those two accessors only are
  removed because the methods no longer override the target interface.
* The ingredient rule keeps the static type of the old `VanillaTypes.ITEM`
  and `ForgeTypes.FLUID` aliases by casting their more precise replacements
  to their respective `IIngredientType` bases. A bare rename can dispatch
  to the wrong overload. Receiver expressions, cross-holder aliases and
  static imports remain out of scope.
* A direct concrete category must be final or package private with no
  modifiers, derive directly from Object, implement only the verified
  category interface, and have a concrete top-level payload. In-graph
  subclasses, competing implementations, overloaded callbacks, access
  through the old interface to a retired getter and unverified callback
  pairs are rejected. Calls through the original getters remain virtual.
  This is not a statement about all possible external package peers.

### Proof and limitations

The complete original graph must type-check under the admitted source SDK.
The JEI-only overlay is recompiled there to compare retained method and
variable bindings, independent of changed resource construction. The merged
overlay must also compile there. On the target the checker independently
attributes the complete preimage and postimage, resolves both accessors,
the exact constructor, payload, holder and every generated ingredient cast,
and rejects new errors. An error must match at its mapped original source
position with its code, message and multiplicity. Indeterminate or excessive
diagnostics are not admitted. This member-only check cannot authorize the
existing strict full-target profiles.

Modern categories require zero target errors at this stage. With a verified
old ingredient/layout pair, the original callback bodies and annotations stay
intact, the legacy cohort is explicitly reported as skipped, and the remaining
target diagnostic count is reported **before** later independent passes. It
is not a clean Port. A different pass still has to prove layout, focus,
drawing, recipe lookup and ingredient-index behavior. No source classes,
features or resources are removed and no reflective bridge is introduced.

### Evidence

One package-scoped modern category, its original independent caller and a
separately compiled subclass exercised 1,024 ordered observations against the
original JEI release, the split target API and the combined target release.
Observations matched byte-for-byte, including fresh object identity, concrete
and interface dispatch, subclassed getters, throwing and null results, item
and fluid overloads, and a modern callback. This is a JVM API test, not a
JEI discovery or graphical-client test. The ordinary CLI also held open
exports, authored subclasses, old-interface calls, explicit implementations,
binding changes, evaluated qualifiers, static imports, missing SDK roles,
overlapping profiles and unresolved modern target members without edits.

