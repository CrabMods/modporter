# Direct reads of client references

The experimental profile **forge1122-typed-client-reference-reads-v1** handles
two client-side reads in a named 1.8.9 source tree. It is an independent
selector. No default rule, full-compilation profile, union of other
selectors or shared runtime is enabled by choosing it.

| Minecraft reference | Target | SRG identity | Required field descriptor |
| --- | --- | --- | --- |
| thePlayer | player | field_71439_g | Lnet/minecraft/client/entity/EntityPlayerSP; |
| theWorld | world | field_71441_e | Lnet/minecraft/client/multiplayer/WorldClient; |

The receiver must resolve to the exact Minecraft class in each SDK.
Supported expressions are a directly named parameter, a private final
instance field on the source owner, the inherited GuiScreen field written
as **this.mc**, and the static, type-qualified **Minecraft.getMinecraft()**.
The rule keeps the receiver, all evaluations, null handling and the order
of reads. It does not migrate a write, add a guard, change threading,
replace the singleton or infer which client objects are initialized.

## Running the profile

Prepare the external UTF-8, twelve-line compiler manifest described in
[the source namespace guide](legacy-layer-names.md). Use the same absolute
paths to the pinned client SDKs (.2318 stable-22 and .2859) and their
support libraries, including the same support profile on line 4. Change
**only line 1** to the selector above. Set the environment variable
**MODPORTER_FORGE189_CLIENT_REFERENCE_INPUTS** to the new file's absolute
path for ForgeTypedClientReferenceReadsPassTest. Use a full JDK and start
with sources that attribute on the old SDK, not an already migrated tree.

~~~sh
modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
  --src "$named" --route-rule-inputs "$MODPORTER_FORGE189_CLIENT_REFERENCE_INPUTS" \
  --rule-report "$logs/client-analysis.json"
modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
  --src "$named" --out "$reads" --offline --no-resolve-deps \
  --route-rule-inputs "$MODPORTER_FORGE189_CLIENT_REFERENCE_INPUTS" \
  --rule-report "$logs/client-port.json"
~~~

Use separate, fresh directories. Check that the intended sites were
accepted with no refusals or errors and inspect the diff. A refused rule
may still leave an **unchanged copy** in the ordinary Port output directory.
Do not replace the source with it.

## What a successful selection means

The old source graph must attribute without errors. Each selected old
spelling must correspond to its own unresolved target field error. After
staging, the stock field owner, concrete receiver role, type and modifiers
are checked again. All other target errors must match by source, translated
position and range, compiler code, message and multiplicity. Missing or
additional errors, ambiguous bindings, broken old sources and unverified
SDKs hold the batch. Comments and strings are not selectors. Escaped
Unicode source and noncontiguous field tokens are deliberately unsupported.

The target graph can still have unrelated errors. A successful read
migration does not certify downstream methods, complete compilation,
gameplay, world loading, physical-client startup or rendering. Keep those
gates independent and verify them on the actual resulting artifact.
