# Reviewed canonical Forge ChunkGenerator codec registration

Use ordinary `port` with `--experimental` and the existing
`--route-rule-inputs` manifest, beginning with
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_CHUNK_CODEC_DEFERRED_REGISTER`.
The default pipeline is unchanged. The closed source graph must have the
exact static ForgeGradle envelope and one canonical native factory site.
Only the statically type-qualified
`DeferredRegister.create(Registries.CHUNK_GENERATOR, namespace)` caller
is supported. The exact target field is `Registry.CHUNK_GENERATOR_REGISTRY`.
Both javac proofs bind the real `(ResourceKey, String)` overload and the
full `ResourceKey<Registry<Codec<? extends ChunkGenerator>>>` field.
The namespace expression remains byte-for-byte. A same-generic dynamic
key, a value-qualified factory, surprising import references, a stale
graph, and an unpinned SDK are refused. This does not port the author's
generator or codec implementation.

The manifest rows use `source<TAB>SHA256<TAB>relative-path` and
`modern-or-target<TAB>SHA256<TAB>absolute-physical-path`. The ordered
compiler inputs are the paired server declaration projection, the
corresponding exact DFU version, and JSR305. Rebuild the projections from
the corresponding official `--installServer` tree, JDK 17, exact
ForgeAutoRenamingTool 0.1.22 all-JAR and SrgUtils 0.6.2:

```sh
python3 derive-chunk-codec-closure.py ORIGINAL_OUTPUT FORGE_47_3_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR original
python3 derive-chunk-codec-closure.py TARGET_OUTPUT FORGE_43_5_INSTALL JDK17_BIN FART_JAR SRGUTILS_JAR target
```

Original 78-class projection SHA-256:
`5a27e6611b3dec5c85f210f9eefaf9564571c77989ea5e418c078f70a8eb368c`.
Target 68-class projection SHA-256:
`4d8e6bbf9b409ebfc9c8191866dcc464d75a0abe125dee96be3a11acc1b63a28`.
These scopes are compiler inputs, not complete joined ForgeGradle SDKs.
No publisher binary is included.

```sh
python3 verify-chunk-deferred-register-cli.py FRESH_OUTPUT JDK17_BIN BEFORE_CP AFTER_CP ORIGINAL_PROJECTION TARGET_PROJECTION ORIGINAL_DFU TARGET_DFU JSR305
```

The verification uses two ordinary configured Port inputs, unchanged
unconfigured reports, explicit refuses, independent target javac, and
bytecode validation of native overload and argument evaluation order.
Separately, the stock 47.3.0 and 43.5.0 Linux witness measured real
RegisterEvent ordering and identity for a registered custom flat subtype
codec, no change to the stock flat codec, and real native RegistryOps
polymorphic JSON encode/decode with equal normalized output and a rejected
unknown codec id. The witness returned before authentication or world
setup; it is not a proof of gameplay, arbitrary registry creation,
arbitrary generator implementation migration, or whole-mod strict.
