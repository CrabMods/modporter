package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import java.io.DataInputStream
import java.nio.file.Path
import java.util.jar.JarFile

/** A stock, cross-side MCP contract. Never treat these files as a named Forge SDK. */
internal class CommonTranslationAbi(
    private val old: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val client: String? = System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT),
    private val server: String? = System.getenv(SERVER),
) {
    fun verify(): Path {
        val source = StockResourceFiles.checked(old,
            "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d", "named Forge 2859 client ABI")
        val targets = listOf(
            StockResourceFiles.checked(client,
                "00b5ebbc33e95ea88c1ab80601599c9827e9aa861d93ccc2cfcbbfd996e86263", "original 1.16.5 client"),
            StockResourceFiles.checked(server,
                "58f329c7d2696526f948470aa6fd0b45545039b64cb75015e64c12194b373da6", "original 1.16.5 server"),
        )
        val reader = read(source, SOURCE)
        require(reader.superclass == "java.lang.Object" && AccessFlag.isPublic(reader.accessFlags))
        val static = AccessFlag.PUBLIC or AccessFlag.STATIC
        reader.check("translateToLocal", "(Ljava/lang/String;)Ljava/lang/String;", static)
        reader.check("translateToLocalFormatted", "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;",
            static or AccessFlag.VARARGS)
        // MCPConfig 1.16.5-20210115.111550 joined.tsrg + snapshot 20210309:
        // ly.a() -> LanguageMap.func_74808_a() -> getInstance().
        // ly.a(String) -> func_230503_a_ (no snapshot rename). Both sides must expose both.
        for (target in targets) {
            val language = read(target, "ly")
            require(AccessFlag.isPublic(language.accessFlags) && language.superclass == "java.lang.Object")
            language.check("a", "()Lly;", static)
            language.check("a", "(Ljava/lang/String;)Ljava/lang/String;", AccessFlag.PUBLIC or AccessFlag.ABSTRACT)
        }
        return source
    }

    private fun read(path: Path, name: String): ClassFile = JarFile(path.toFile()).use { jar ->
        val entry = requireNotNull(jar.getJarEntry(name.replace('.', '/') + ".class"))
        require(entry.size in 1L..65536L)
        DataInputStream(jar.getInputStream(entry).buffered()).use { stream ->
            ClassFile(stream).also { require(it.name == name && stream.read() == -1) }
        }
    }

    private fun ClassFile.check(method: String, descriptor: String, flags: Int) {
        require(methods.single { it.name == method && it.descriptor == descriptor }.accessFlags == flags) {
            "Unexpected common language method: $name.$method$descriptor"
        }
    }

    companion object {
        const val SOURCE = "net.minecraft.util.text.translation.I18n"
        const val TARGET = "net.minecraft.util.text.LanguageMap"
        const val SERVER = "MODPORTER_FORGE1165_COMMON_LANGUAGE_SERVER"
    }
}
