# Forge 1.18.2 to 1.19.2: model parent and texture keys

Use the ordinary experimental Analyze or Port entry point and set the JVM
property `modporter.forge1182.modelResourceArgumentsEvidence` to four
tab-separated fields: SHA-256 of the old compiler manifest, its absolute path,
SHA-256 of the target compiler manifest, its absolute path. The property is
absent by default. Do not combine it with the standalone static-key or JEI
profiles. The rule ID is `forge-typed-model-resource-arguments`.

Each manifest is UTF-8, one SHA-256, tab and absolute, physical JAR path per
line. The order is the exact ForgeGradle 5.1.77 named SDK (40.3.0 or 43.5.0),
DataFixerUpper (4.1.27 or 5.0.28), Brigadier 1.0.18, Guava 31.0.1-jre and
Gson 2.8.9. See the independent MODEL_RESOURCES pins in
HistoricRegistryAndTickClasspath. A different archive, including a rebuilt
SDK with a different byte digest, is not automatically interchangeable.
For integration tests, set the two manifest paths in the test JVM via
`modporter.test.modelOldManifest` and `modporter.test.modelTargetManifest`.
No generated source, extra mod JAR, implicit dependency or platform source
declaration is admitted.

The compiler must resolve an actual override of ModelProvider.registerModels
or BlockStateProvider.registerStatesAndModels, and the stock public
ModelProvider.withExistingParent(String, ResourceLocation) or
ModelBuilder.texture(String, ResourceLocation) overload. A direct literal slot
and canonical constant namespace and path are required. The other String
overload, including a texture alias like "#layer0", is left untouched. The
factory fromNamespaceAndPath calls the checked two-String constructor on
both audited SDKs. The migration changes only the construction prefix at the
original allocation. A top-level static final key in the same graph can
supply multiple slots; the initializer is changed once, never inlined or
copied. An evaluated qualifier, authored override, unaccounted constructor,
unrelated static key, unstable initializer, mixed source graph or failed
target binding prevents publication of this rule's changes.

The compiler checks the complete proposed postimage before the atomic write.
Both sides must agree on provider, method role, result type, slot order,
resource identifiers, aliases and original argument text. The original
source and compiler inputs are checked again immediately before publication.
This rule is not a claim that a general model provider will generate
identical content. Asset availability, provider scheduling, validation,
custom loaders and Minecraft rendering require their own evidence.

