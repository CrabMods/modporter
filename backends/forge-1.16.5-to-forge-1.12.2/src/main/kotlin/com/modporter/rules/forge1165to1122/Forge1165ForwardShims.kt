package com.modporter.rules.forge1165to1122

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

// SHA-256 of the complete UTF-8 bytes following the path-bound package statement.
// Pins are for the default Forge1122 generator variants only. A new generator
// or optional code section needs separate review before it can authorize deletion.
private val forwardShimDigests = mapOf(
    "ModporterLegacyConfiguration" to "aff6b1e8b3da614b2a9c94a9d46b7b06a20361c8eecde00e229a5dc3e824354d",
    "ModporterLegacyLoader" to "9f7c19e246f0dc51c118481a566ca51e482606c91210399ef156d8af679429ed",
    "ModporterLegacyBlockEnums" to "01a7eb14a1678b01121358bea303a29bb43a579fdac6e60e363f5efed866da17",
    "ModporterLegacyLwjgl" to "1822aabb06e2bb9f3a96278f0ff43c81334a61fdcc114cdab6dc173d54476aa9",
    "ModporterLegacyModels" to "c02e812bf2c36ffeeb6070c70b0d062e890bbd1476127303c7da9bc6825b711d",
    "ModporterLegacyRegistries" to "b6e100873fcf352c93d949aae3508c62fb5df85ae74a55e7d41da5df19b934a6",
    "ModporterLegacyWorldCompat" to "2a25dff34be658b1699a3bafd2cdef960f240f4b8774b54ff8024c6ade012142",
    "ModporterLegacyResourceLocations" to "32c8f3666bb9588e05246c0a358115206dfff03a17c43976ade8fc96058ea73d",
    "ModporterModBusRegistrations" to "44523051efa3dd46b4ea21c364bdc24eefa6c15031b660493c416fdc548abdfd",
)

internal fun verifiedForwardShim(javaRoot: Path, file: Path): String? {
    val name = file.fileName.toString().removeSuffix(".java")
    val expected = forwardShimDigests[name] ?: return null
    val pkg = javaRoot.relativize(file.parent).joinToString(".")
    if (!pkg.matches(Regex("""[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)*"""))) return null
    val header = "package $pkg;"
    val source = Files.readString(file, UTF_8)
    if (!source.startsWith(header)) return null
    var body = source.substring(header.length)
    if (name == "ModporterModBusRegistrations") {
        // Exactly three copies of one literal or qualified constant, and one
        // resource namespace. Never erase a declaration, statement or member.
        val id = Regex("""(?<=name : ")[a-z][a-z0-9_]*(?=:" \+ name\);)""").findAll(body).singleOrNull()?.value ?: return null
        val ref = Regex("""(?<=OWN_MOD_ID = )(?:"$id"|[A-Za-z_]\w*(?:\.[A-Za-z_]\w*)+)(?=;)""")
            .findAll(body).singleOrNull()?.value ?: return null
        val annotation = "modid = $ref, bus = Mod.EventBusSubscriber.Bus."
        if (body.split(annotation).size != 3) return null
        body = body.replace(annotation, "modid = @, bus = Mod.EventBusSubscriber.Bus.")
            .replace("OWN_MOD_ID = $ref;", "OWN_MOD_ID = @;")
            .replace("name : \"$id:\" + name);", "name : \"@:\" + name);")
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(UTF_8))
    return source.takeIf { HexFormat.of().formatHex(digest) == expected }
}

internal fun matchesShimSnapshot(path: Path, expected: String): Boolean =
    Files.isRegularFile(path, NOFOLLOW_LINKS) && Files.readAllBytes(path).contentEquals(expected.toByteArray(UTF_8))
