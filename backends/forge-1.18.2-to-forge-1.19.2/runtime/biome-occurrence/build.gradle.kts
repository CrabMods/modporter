import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile
import org.gradle.api.tasks.bundling.Jar

plugins { java }

group = "com.modporter.compat"
version = "0.2.0"
java { toolchain.languageVersion.set(JavaLanguageVersion.of(17)) }
sourceSets.named("main") {
    java.srcDir("../../src/main/java/com/modporter/compat/biomeoccurrence/provenance")
}

// Exact source validation classpath, in native class-loading order. No fat JAR substitution.
val authorizedNamedArtifacts = listOf(
    "forge-1.19.2-43.5.0_mapped_official_1.19.2.jar" to "d3a7bf19f214dccbce1bcea3e2fd67ac4d342d519461efcab29dc53d9af301b4",
    "javafmllanguage-1.19.2-43.5.0.jar" to "5952204ba4db34b9c0066988a5994f8eb414b32e970e7d2a03fd7dfe7a91877f",
    "fmlcore-1.19.2-43.5.0.jar" to "2695a3da2aae8e012a70530ca7e9ba3a537d6dc91f9c9ee97ae1fb8ec4cbb1c2",
    "fmlloader-1.19.2-43.5.0.jar" to "9bd37410c7175b36b7f63f5740150ce0f5092d0b28428bc491d21c44370c4f23",
    "guava-31.0.1-jre.jar" to "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9",
    "forgespi-6.0.0.jar" to "f7bbe556d381b9c138aae2a348ddf42ecb72de4f1f181c11df0ccc5234e494f0",
    "eventbus-6.0.3.jar" to "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897",
    "mixin-0.8.5.jar" to "ca15a907e4d1f6b38cefed51d7df96a83347dcfb0bc8ced53111519e991d887d",
    "log4j-api-2.19.0.jar" to "5ccb24ad9f92e768d0bc456d3061a737951262df803e004d2cad096b75a88d60",
    "slf4j-api-1.8.0-beta4.jar" to "602b712329c84b4a83c40464f4fdfd0fe4238c53ef397139a867064739dbf4e0",
    "failureaccess-1.0.1.jar" to "a171ee4c734dd2da837e4b16be9df4661afab72a41adaf31eb84dfdaf936ca26",
    "brigadier-1.0.18.jar" to "edc4926aa4b49010f6e7ac46efd623fb38f9517344d26f6251d79a26a9738c0b",
    "datafixerupper-5.0.28.jar" to "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d",
    "gson-2.8.9.jar" to "d3999291855de495c94c743761b8ab5176cfeabe281a5ab0d8e8d45326fd703e",
    "fastutil-8.5.6.jar" to "5021369bdc72e2ca24222d036c9b35c9733dc9c082a0891c4dba5a583663f30b",
)

val namedSdkClasspath = files(providers.provider {
    val text = providers.gradleProperty("modporter.forge1192BiomeRuntime.namedClasspath").orNull
        ?: error("Set modporter.forge1192BiomeRuntime.namedClasspath for the opt-in runtime check")
    val entries = text.split(File.pathSeparatorChar)
    require(entries.isNotEmpty() && entries.none(String::isBlank)) {
        "Expected the ordered Forge 1.19.2 named SDK and resolved dependencies"
    }
    val paths = entries.map {
        val p = Path.of(it)
        require(p.isAbsolute && Files.isRegularFile(p)) { "Expected an absolute named SDK JAR path: $it" }
        p.toRealPath()
    }
    require(paths.size == authorizedNamedArtifacts.size) {
        "Expected ${authorizedNamedArtifacts.size} ordered named SDK classpath artifacts"
    }
    paths.forEachIndexed { index, file ->
        require((0 until index).none { Files.isSameFile(paths[it], file) }) {
            "Duplicate named SDK classpath file at index $index"
        }
        val (name, expectedSha256) = authorizedNamedArtifacts[index]
        require(file.fileName.toString() == name) { "Expected $name at SDK index $index: $file" }
        val hash = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                hash.update(buffer, 0, read)
            }
        }
        require(HexFormat.of().formatHex(hash.digest()) == expectedSha256) {
            "Named SDK classpath SHA-256 mismatch at index $index: $name"
        }
        JarFile(file.toFile(), false).use { jar ->
            val manifests = jar.entries().asSequence()
                .filter { it.name.equals("META-INF/MANIFEST.MF", ignoreCase = true) }.toList()
            require(manifests.size <= 1 && manifests.all { it.name == "META-INF/MANIFEST.MF" && !it.isDirectory }) {
                "Ambiguous SDK JAR manifest: $name"
            }
            val mf = jar.manifest
            require(mf == null || (mf.mainAttributes[Attributes.Name.CLASS_PATH] == null &&
                mf.entries.values.none { it[Attributes.Name.CLASS_PATH] != null })) {
                "Named SDK JAR may not add manifest Class-Path entries: $name"
            }
        }
    }
    paths.map(Path::toFile)
})

dependencies {
    compileOnly(namedSdkClasspath)
    testImplementation(namedSdkClasspath)
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
    // This is source validation, not the separate native AP/remap packaging lane.
    options.compilerArgs.add("-proc:none")
}
// Do not put a named-only mod JAR on any production or publication path.
tasks.withType<Jar>().configureEach { enabled = false }

val codecSmoke by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Checks historical category IDs and compressed ordinals with the pinned native codec"
    dependsOn(tasks.named("testClasses"))
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) })
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.modporter.compat.biomeoccurrence.LegacyBiomeCategorySmoke")
}
tasks.test { enabled = false }
val operatorProjectSmoke by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Checks explicit operator pins, artifacts and one-shot project evidence with tiny generated inputs"
    dependsOn(tasks.named("testClasses"))
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(17)) })
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.modporter.compat.biomeoccurrence.provenance.NativeBiomeOperatorOptInSmoke")
}
tasks.named("check") { dependsOn(codecSmoke, operatorProjectSmoke) }
