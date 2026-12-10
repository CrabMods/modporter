# Forge 1.18.2 → 1.19.2: source dependency ancestry

The experimental chat-factory pass defaults to refusing chat wildcard imports if
it cannot establish that inherited member types do not shadow Minecraft's chat
types. To resolve a declared external parent, supply the **actual source
compile** dependencies (not target jars) as an optional operator-attested
supplemental manifest.

Set the JVM property `modporter.forge1182.sourceClasspathManifest` to the path
of a TSV file. Each line is `<lowercase SHA-256><tab><absolute local jar path>`.
Supply the complete supplemental ancestry as it was present at source compile
time, excluding the standard Minecraft, Forge, and Java definitions presumed by
this experimental route. Do not put credentials in this file. Keep both the
manifest and its input files stable for the duration of the port. No dependency
is downloaded, loaded as executable code, or allowed to execute processors.
The pass does not infer dependencies from the source build or execute Gradle.

The pass checks each supplied hash and narrowly reads class-file ancestry and
member-type declarations transitively. It refuses unknown ancestors, authored
source package conflicts, inherited chat shadows, conflicting JAR definitions,
and multi-release JARs. No external inheritance is assumed without the
manifest. Optional ancestry only changes source attribution; it is not a build,
client, gameplay, or Linux Strict receipt.
