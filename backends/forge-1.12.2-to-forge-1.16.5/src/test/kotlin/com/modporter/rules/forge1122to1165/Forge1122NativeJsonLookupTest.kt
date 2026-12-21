package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1122NativeJsonLookupTest {
    @TempDir lateinit var work: Path

    @Test fun `proved value accessors move together and unsupported native calls do not partially install`() {
        val old=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        val target=System.getenv(Forge1122NativeJsonUtilsPass.CANONICAL_JSON_TARGET_ABI_ENV)
        val gson=System.getenv("MODPORTER_FORGE1122_GSON_ABI")
        assumeTrue(old!=null&&target!=null&&gson!=null)
        val pass=Forge1122NativeJsonUtilsPass(sourceAbi=old,canonicalJsonTargetAbi=target,gsonAbi=gson)
        val file=work.resolve("src/main/java/Closed.java")
        Files.createDirectories(file.parent)
        val source="""
            import com.google.gson.JsonObject;
            import net.minecraft.util.JsonUtils;
            class Closed {
               int f(JsonObject input) {
                  JsonObject box=JsonUtils.getJsonObject(input,"bbox");
                  return JsonUtils.getInt(box,"depth",17);
               }
            }
        """.trimIndent()
        Files.writeString(file,source)
        assertEquals(1,pass.analyze(work).changes.size)
        assertEquals(source,Files.readString(file))
        assertEquals(1,pass.apply(work).changes.size)
        assertTrue("JSONUtils.getInt(box,\"depth\",17)" in Files.readString(file))
        val bad=source.replace("return JsonUtils.getInt", "if(JsonUtils.isNumber(box))return -1;return JsonUtils.getInt")
        Files.writeString(file,bad)
        assertTrue(pass.apply(work).changes.isEmpty())
        assertEquals(bad,Files.readString(file))
    }
}
