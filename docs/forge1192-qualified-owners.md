# Forge 1.18.2 → 1.19.2: source binding for registry handles and scheduling

The normal experimental source fallback no longer treats an exact import as
proof of the receiver. Java pattern variables can have the same spelling as
an imported type. A member type inherited from a different file can take
precedence over that import even inside a matching class-literal guard.

* `forge-typed-registry-handle-rename`: report each accepted historical
  entity and block-entity selector. Also recognize a clean fully qualified
  `net.minecraftforge.registries.ForgeRegistries` chain in the 1.18.2
  fallback. The narrower 1.18.1 profile does not acquire that path.
  Evaluated receivers, ambiguous package roots, matching Java 17 pattern
  bindings, imported static values, unresolved inheritance and authored
  Forge declaration prefixes do not authorize edits.
* `forge-data-provider-enabled`: support qualified generator types and
  class literals, and a directly borrowed top-level `var` local. An
  existing exact runtime class guard is still required. A user-owned
  namesake top-level DataGenerator can therefore use an unambiguous fully
  qualified Minecraft type without being confused with it. Unguarded
  calls are now visible as holds, not silently accepted. No guard is
  inserted or moved, and no argument is extracted from the original
  side branch.
* Retain event accessor safety when a source-defined enclosing type
  mimics a package path, or a member type inherited from another unit
  can shadow the event import. Main and generated source names are
  inspected by declaration, with Unicode decoding independent of the
  JavaParser edit coordinates.

A two-site counterexample compiled on both sides before the correction:
the registry expression read a different author field and the scheduler
called a different author overload. Its output changed from
`first:value|source` to `second:true:value|target`. The corrected ordinary
route reports both sites, leaves the source unchanged, and restores the
original output. A separate four-file guarded cohort records five enabled
scheduling sites and two qualified registry handles; both sides compile
with JDK 17 and the authentic 40.3.0 and 43.5.0 API inputs. This does not
assert arbitrary Java source resolution, downstream provider execution,
registry population, world loading or mod-level acceptance.

