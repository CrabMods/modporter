# Native event slots, Forge 1.12.2 2.0.0

This is a **separate, incompatible** version of
`com.modporter:forge1122-legacy-runtime`, not a cumulative 1.x build. Do
not mix this version and a legacy runtime in one installation. Different
bytecode lives under `legacy.nativeevents`, so a previous helper cannot
satisfy the generated linkage. No old capability, bootstrap or artifact
hash is redefined.

The JAR declares its own Maven coordinate and a standard Forge `FMLAT`
resource. The latter widens exactly nine named Forge event fields from
private to public. It does not remove finality. Only LivingHurtEvent.amount
is mutable. The visibility change is global to a running loader. This
requires explicit selection, a compatible pack and the audited artifact;
do not apply it where other transformers replace these classes or fields.

The seven helper APIs read the declared slots directly, even on an instance
whose class overrides the new getters. The hurt write is a direct field
assignment with its original float result. Resolution of a field reference
happens before a null receiver check (JVMS 6.5 getfield). At linkage each
helper reads its slots with a null receiver once, accepting only the expected
NullPointerException. A missing or inaccessible field fails linkage. No
helper looks up a member by name at runtime or uses a virtual getter. Only
Forge's own standard loader handles its own embedded configuration.

## Offline build

Use Temurin 8u514-b01 and the original 2859 named SERVER export. The build
verifies the SDK, ASM 5.2, Guava 21.0, LaunchWrapper 1.12, Log4j API 2.8.1
and exact configuration SHA-256 values before use. It invokes the original
Forge AccessTransformer in a temporary compiler view, checking the complete
normalized classes against independent access-bit-only changes. All game
types keep their named/SRG class names and all referenced members are
Forge event fields, not remapped Minecraft members. Neither the view nor
any SDK classes are packaged. No runtime test uses the compiler view.

```sh
python3 build.py --java-home "$JAVA8_HOME" --sdk "$SERVER_NAMED" \
  --asm "$ASM52" --guava "$GUAVA21" --launchwrapper "$LAUNCHWRAPPER" \
  --log4j "$LOG4J_API" --output forge1122-legacy-runtime-2.0.0.jar
```

The output must have SHA-256
`70e5bdd355b0d7cd036ccdc6aa5fab8ad8d998d99c45a40ac81ab7cdd9e5e42b`.
The build does not overwrite an existing file or issue a validation receipt.

## Differential scope

The isolated native probe used two separately compiled consumer JARs with
standard ContainedDeps entries. Forge 2859 LibraryManager extracted and
resolved one artifact. The LaunchWrapper probe registered the two official
ATs, using the resource read from that artifact by ModAccessTransformer.
The consumers returned one shared ABI anchor. The same class bytes with no
FMLAT attribute failed with IllegalAccessError. No consumer or runtime was
preinstalled on the probe JVM's application classpath.

Native 2318 and 2859 observations matched in 4,109 rows (SHA-256
`64e53d5d0a801426a751d386ffff15be8908b3a9e4ead5f7a0d1aac7d97ca93b`).
This includes raw float bits, nested assignment order, null receiver/RHS,
an original live drops list, source identity and null event references.
Eleven deliberate virtual accessor calls hit their overriding methods; the
direct helpers did not. This is not a real player/world test, full automatic
mod discovery, a Gradle build of a generated mod, or a whole-game claim.
