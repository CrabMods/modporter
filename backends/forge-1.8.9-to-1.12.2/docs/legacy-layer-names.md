# Layer SRG names: old-source preparation

This **opt-in** stage is only for Java that mixes SRG layer selectors with
the 1.8.9 stable-22 namespace. It does not port the renderer. In particular
RenderLiving.setLightmap on the 1.12.2 SDK has only one argument; the old
two-argument call **still needs a separate migration**. The rule never drops
the float, substitutes a constant, or fires the call early.

Use an external UTF-8 text file with exactly 12 lines. The first line chooses
the profile; the other inputs use the usual pinned client compiler pair
(Forge189PinnedSourceCohort). Replace all /absolute paths with your own.

~~~text
forge1122-typed-legacy-layer-names-v1
/absolute/old-named-sdk.jar
/absolute/target-named-sdk.jar
forge189-1122-linux-client-compile-support-v1
/absolute/log4j-api-2.0-beta9.jar
/absolute/netty-all-4.0.23.Final.jar
/absolute/lwjgl-2.9.4-nightly-20150209.jar
/absolute/log4j-api-2.8.1.jar
/absolute/netty-all-4.1.9.Final.jar
/absolute/lwjgl-2.9.4-nightly-20150209.jar
/absolute/guava-17.0.jar
/absolute/guava-21.0.jar
~~~

Supply the exact .2318 stable-22 and .2859 client SDK bytes pinned in the
backend. Do not include dependencies or classes under the input tree. Let
MODPORTER_FORGE189_LAYER_NAMES_INPUTS point at the external file for the
paired JUnit tests. With a full JDK and the normal CLI, use separate fresh
directories for each step:

~~~sh
modporter analyze --experimental --from forge@1.8.9 --to forge@1.12.2 \
  --src "$original" --route-rule-inputs "$MODPORTER_FORGE189_LAYER_NAMES_INPUTS" \
  --rule-report "$logs/namespace-analysis.json"
modporter port --experimental --from forge@1.8.9 --to forge@1.12.2 \
  --src "$original" --out "$named" --offline --no-resolve-deps \
  --route-rule-inputs "$MODPORTER_FORGE189_LAYER_NAMES_INPUTS" \
  --rule-report "$logs/namespace-port.json"
~~~

Check that the intended sites were accepted, there are no errors or
refusals, the diff only contains the expected member spellings, and the
whole named source still builds with its original SDK. Then use "$named" as
the source of the next ordinary migration. Do not overwrite the original.

Supported selections:

* Both protected armor model field writes, in order, in a direct anonymous
  stock LayerBipedArmor.initArmor override. A half pair, a raw spelling that
  already binds, or a field shadow is not a reason to guess.
* The original two-argument lightmap invocation on a private final
  renderer field; both arguments must be identifiers. The method must
  actually resolve to the native RenderLiving declaration.

Each raw member spelling must account for an individual missing-member
diagnostic. Named old attribution covers all Java units, including siblings.
The target check reads only the real SDK declarations. It does **not**
compile the target mod or establish client behavior. Other unresolved old
symbols prevent publication of the batch.
