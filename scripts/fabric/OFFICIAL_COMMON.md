# Official names: shared Java and Fabric callbacks (H1)

This is an **opt-in, non-exporting** backend for one source shape. It is not
a fallback, does not select projects by ID and does not claim an effective
Gradle graph. It consumes Java in `common/src/main/java` and
`fabric/src/main/java`, compiling common separately and again as part of
the declared Fabric source set. No other loader conversion or test runs.
No project-supplied program, processor, plugin, game or build script is run.

## Operator contract

Use a trusted JDK 21 (`JAVA_HOME`) and Python 3.11+. From the checkout:

```sh
base=(--src "$ORIGINAL" --lock "$SDK" --profile "$PROFILE"
      --trusted-profile-sha256 "$PROFILE_PIN")
python3 -B scripts/fabric_official_common.py "${base[@]}" > preview.json
# Only after an independent project review. The approved bytes must be
# exactly review_document_utf8, including its trailing newline.
python3 -B scripts/fabric_official_common.py "${base[@]}" \
    --intent "$APPROVAL" --trusted-intent-sha256 "$APPROVAL_PIN" > verified.json
```

Without a separate, matching intent the result is `REVIEW_REQUIRED`, not
a completed port. With it, the rebuilt stage is `INTERMEDIATE_ONLY` and
can be consumed by another private in-memory stage. Neither invocation
writes a converted project or archive. Review covers the exact entire
source snapshot, output digest, paths, source and target API bindings,
service provider(s), limitations, SDK, local profile and implementation.
A stale plan or changed input must be reviewed again. Redact receipts
and private approval files before sharing; no game or mod inputs belong
in this repository.

* The usual two-target Fabric SDK lock is a **pin**, not a build result.
  H1 Loader is 0.18.4. The trusted JSON profile uses schema 1, kind
  `fabric-official-common-inputs.v1`, `source_tree_sha256` (the Fabric
  scanner's path, content and mode digest), `sdk_lock_sha256` (exact raw
  lock bytes), and `environment`. Obtain all pins independently.
* `environment.inputs` has the existing five qualified H1 roles:
  `old_api`, `new_api`, `access_libraries` (old), `libraries` (new)
  and `tools`. Each file is an absolute `{path,sha256}` JAR pin; the last
  three roles are ordered arrays. Tools are the reviewed ASM 9.9, ASM
  tree, Gson and error-prone annotations set. Loader, Mixin and the
  named class inventories are checked in addition to file digests.
  Neither source nor dependency JARs can extend the compiler classpath.
* `environment.mapping_io` is the absolute path to mapping-io 0.8.0.
  `environment.upstream` has keys `1.20.1`, `1.21.1`, each with absolute
  paths `tiny` (official names to intermediary, including inherited
  entries), `fapi` (original aggregate), `spectre` (common JAR). Exact
  SHA-256s are in `PAIRS`. No Maven resolution or download occurs.
* Game and API packs are operator material, not generated from a newer
  version of the project. Use original named client class data plus
  version.json, not a patched game. The **first** library on each side
  contains the named API classes remapped together against the real
  intermediary game hierarchy: Fabric API base, blockrenderlayer-v1,
  entity-events-v1, item-group-api-v1, lifecycle-events-v1, networking-api-v1,
  object-builder-api-v1 and rendering-v1 from 0.90.0+1.20.1 / 0.104.0+1.21.1;
  Cardinal Components base and entity 5.2.1 / 6.1.2; SpectreLib Fabric
  0.13.15+1.20.1 / 0.17.2+1.21. Class-set hash is SHA-256 over sorted
  `entry name UTF-8, NUL, raw SHA-256(class)`, omitting module-info.
  The rest are pinned compiler dependencies (not a runtime lock).
  Author Gradle dependencies and Parchment layering are not evaluated.
* Compiler visibility comes directly from two authenticated Fabric API
  nested JARs. Read only `transitive-accessible` records for the two
  creative tab keys and the block entity renderer factory. Use the pinned
  Loader's actual ClassTweaker on independent class snapshots. The ASM
  result must equal the input with just these three private-static access
  flags changed to public-static. Neither game JAR is altered. This is
  not proof that access takes effect at launch.

## Rules and review boundary

Javac 17 attribution, JDK 21 target attribution and both independent
compilations are mandatory. Modified callbacks must override the exact
new declarations or the stage refuses. Class/member bindings, not token
replacement or project strings, drive code edits.

* Use validated resource factories and the same separator/default
  namespace. The config predicate becomes a null check on tryParse, not
  an unchecked constructor. A registered, null-guarded effect is wrapped
  through the live registry, retaining the original service lookup, null
  branch, duration, amplifier and copy path. A copied instance already
  supplies a holder. Require the declared Fabric service implementing
  the direct effect lookup. Custom hover names check CUSTOM_NAME, not
  ITEM_NAME or a comparison to the default display name. This assumes a
  valid stack converted by the target game, not arbitrary malformed NBT.
* A bed-derived use override must ignore the hand and return only SUCCESS
  and CONSUME. Keep its public body as the single implementation. Both
  hands enter useItemOn first, even with an empty stack. Preserve the
  original consuming result and ITEM_USED_ON_BLOCK trigger. Returning
  PASS to the no-item hook would skip offhand and change the criterion.
  Keep a direct no-item entry for callers; the consuming path never
  invokes both. A third-party override returning any other result is
  unsupported and fails visibly. Destroy callbacks preserve statement
  order, original side effects and omissions. A direct callback returns
  the input state; a single unconditional super result is propagated.
* Existing public tooltip methods are retained, and the new Context
  overload forwards the same stack, list and flags once. The old level
  must be unused, and the bridge passes a typed null; a third-party
  subclass may see null and an untyped null literal may require a cast.
  Original NBT methods also remain: the new provider overload delegates
  once, without manufacturing a registry. Migrate only the attributed
  CCA imports. Update the Spectre initializer type **and** the prelaunch
  entrypoint key together. Do not combine or rename other descriptors.
* For each S2C ID prove a constant, distinct key, a single direct
  PacketByteBufs sender and one unconditional client receiver, using the
  **same field** and ordered wire types. Supported fields are the two
  reviewed game enums, BlockPos, a Vec3 narrowed to Vector3f, and boolean.
  Resolve every buffer member, preserve wire order and enum type, capture
  block coordinates and vector values at send time, and retain the typed
  consumer call. Original direct main initialization remains in order.
  Register each playS2C codec at its end. The new Fabric receive layer
  already invokes Minecraft.execute, so the moved consumer must not
  enqueue a second task. Fail on mismatched fields, contextual captures,
  active side effects on the ID holder, escapes or extra users. Public
  channel fields stay writable, but a different value after registration
  is explicitly refused on send/registration, not silently redirected.
  Project mutations are not allowed. Third-party mutation, pre-main sends,
  scheduling by extra wrappers, malformed packets, and peers outside the
  migrated pair are **not** covered.

## Verification

```sh
python3 -B -m unittest discover -s scripts/fabric_tests
python3 -B scripts/fabric_tests/native_official_common.py \
    --src "$ORIGINAL" --profile "$PROFILE" --trusted-profile-sha256 "$PROFILE_PIN"
```

The offline SDK test uses a different synthetic Java project against the
real game and library types, including the paired receiver and bridge
callbacks, with fail-closed counterexamples. Both runners avoid unrelated
loader tests. These checks neither package assets nor attest AP, Loom,
Knot, packet exchange, client rendering, server startup, saves, Linux
Candidate, Headless, Windows or H2 admission.
