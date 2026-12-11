# Reviewed Boolean gamerule factory access

Forge 47.3.0 ships a public access transformer for the native
`GameRules.BooleanValue.create(boolean, BiConsumer)` factory. The same
SRG method, descriptor and factory behavior exist in Forge 43.5.0,
which ships access for `GameRules.register` but not this factory.
No game rule, callback or world configuration is synthesized by this rule.

The opt-in ordinary ModPorter header is
`profile<TAB>PUBLISHER_1201_TO_FORGE_435_BOOLEAN_GAMERULE_CALLBACK_ACCESS`.
The reviewed source bundle must already own the standard ForgeGradle
`minecraft.accessTransformer` file at
`src/main/resources/META-INF/accesstransformer.cfg`. Attributed source must
directly call the two-argument native Boolean factory (Boolean literal
default and two-argument lambda) as the third argument to the exact native
registration method with a literal rule name. The independently staged
target scope must retain the original Java bytes and existing AT bytes and
add just the exact SRG factory directive. The rule refuses a conflicting
existing BooleanValue directive, custom Gradle owner, source shadow,
stale projection, or unauthenticated SDK. No other methods, fields, or
class visibility are widened, no author ABI or callback changes, and no
runtime or signing record is added. It is not a new default port rule.

Run `derive-gamerule-at-closure.py ROLE STOCK_INSTALL BASE_NAMED_TSV JDK17_BIN
OFFICIAL_AT_FAT_JAR FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUTPUT` for original and
target. The base named inputs are the already-reviewed 328-declaration
`structure-command-reference` compiler closure
`265e1c36a3dc75a7cac9afba568c07ae5417ce95607e0d7503476425c9434646`, and
the full canonical named 43.5 SDK
`17413559bdc5cd006b16bc5f7e9ba120e4dc278cbd98e5ea42c844f5babc997b`.
The producer verifies official Forge binaries and tooling, runs the native
access transformer and remapper, and derives small compiler projections
`d7e94e86a02534fa01092c93aa6c1c3e432e7f3326ca4b9f623ec1c5f87770e2` and
`1faa13b9d272c4bbd43c328a84bb0ba308882582484947bb50af4b5ddf76e8e4`.
These projections are not replacement SDKs.

Run `verify-gamerule-access-ordinary.py JAVA CLI_CP ORIGINAL_AT_TSV
TARGET_AT_TSV FRESH_OUTPUT` for normal CLI output and pre-copy refusals.
Independent target javac on the same emitted Java without the native AT
rejects the two-argument factory as not public.

Run `replay-native-gamerule-access.py ROLE ORDINARY_PROJECT STOCK_INSTALL
COMPILER_TSV JDK17_BIN FART_JAR SRG_TO_OFFICIAL_MAP FRESH_OUT run` for the
new scoped authentic Forge loader replay. Feed the fixture original project
on 47.3.0 and the actual ordinary-port project on 43.5.0; the fixture JAR
embeds the respective AT resource exactly. Both observed the same native
registration snapshot behavior, default value, null-server behavior and
stored callback output. The witness directly exercises the function retained
by the native factory; it does not assert callback delivery through a live
server or network packet. No world is opened, and no third-party source,
SDK, or compiled fixture is included in this rule.
