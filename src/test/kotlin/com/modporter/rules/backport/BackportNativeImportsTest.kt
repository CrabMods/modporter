package com.modporter.rules.backport

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BackportNativeImportsTest {
    @TempDir lateinit var root: Path
    private val source get() = root.resolve("src/main/java/demo/View.java")
    private val modern = "net.minecraft.world.entity.vehicle.minecart"
    private val target = "net.minecraft.world.entity.vehicle"
    private val subject = """
        package demo;
        import $modern.MinecartChest;
        import $modern.MinecartHopper;
        final class View {
            static boolean exact(Object value) {
                if (value.getClass() == MinecartChest.class || value.getClass() == MinecartHopper.class) return true;
                return false;
            }
        }
    """.trimIndent()

    private fun write(text: String) {
        Files.createDirectories(source.parent)
        Files.writeString(source, text)
    }

    private fun project(text: String, expected: String) {
        write(text)
        val result = BackportIdentifierPass().analyze(root)
        assertTrue(result.errors.isEmpty(), result.toString())
        val edit = result.changes.single()
        assertEquals(text, edit.before)
        assertEquals(expected, edit.after)
        assertEquals(text, Files.readString(source))
        assertEquals(NeoBackportNativeImports.SECTION, result.notes.single().section)
        assertTrue(result.notes.single().text.contains("Do not infer"))
        assertEquals(edit, BackportIdentifierPass().apply(root).changes.single())
        assertEquals(expected, Files.readString(source))
        assertTrue(BackportIdentifierPass().apply(root).changes.isEmpty())
    }

    private fun untouched(text: String) {
        write(text)
        val result = BackportIdentifierPass().apply(root)
        assertTrue(result.changes.isEmpty(), result.toString())
        assertEquals(text, Files.readString(source))
    }

    @Test fun sameNamesRemainInPlace() {
        project(subject, subject.replace(modern, target))
        val api = subject.replace("final class View", "interface View")
            .replace("package demo;", "package demo; import net.neoforged.neoforge.transfer.ResourceHandler;")
            .replace("interface View", "interface View extends net.neoforged.neoforge.items.IItemHandler, ResourceHandler<Payload>")
        project(api, api.replace(modern, target))
    }

    @Test fun preserveCommentStringsAndLineEndings() {
        val input = subject.replace("package demo;", "package demo; /* $modern.MinecartChest */")
            .replace("return false;", "String name = \"MinecartHopper\"; return false;")
            .replace("\n", "\r\n\t")
        project(input, input.replace("import $modern.", "import $target."))
    }

    @Test fun classHeaderOnlyNotInheritanceOrMemberAccess() {
        val owner = "net.minecraft.world.entity.projectile"
        val src = "package demo; import $owner.arrow.AbstractArrow; class View<T extends AbstractArrow> extends Base<T> {}"
        project(src, src.replace(".arrow.", "."))
        untouched(src.replace("T extends AbstractArrow> extends Base<T>", "T> extends AbstractArrow"))
        untouched(src.replace("{}", "{ AbstractArrow extra; }"))
        untouched(src.replace("{}", "{ Class<?> key = AbstractArrow.class; }"))
        untouched(src.replace("{}", "{ Object call() { return AbstractArrow.make(); } }"))
        untouched(src.replace("{}", "{ Object ref = AbstractArrow::make; }"))
        untouched(src.replace("T extends AbstractArrow", "T extends AbstractArrow & Another"))
    }

    @Test fun unusedImportsOnlyNeverRewriteMemberReferences() {
        val render = "net.minecraft.client.renderer"
        val noUse = "package demo; import $render.rendertype.RenderType; class View {}"
        project(noUse, noUse.replace(".rendertype.", "."))
        for (use in listOf("RenderType x;", "RenderType x = RenderType.solid();", "Object y=RenderType::solid;",
            "Class<?> x = RenderType.class;", "Object z = RenderType.Nested.INSTANCE;")) {
            untouched(noUse.replace("{}", "{ $use }"))
        }
        val criterion = "package demo; import net.minecraft.advancements.criterion.InventoryChangeTrigger; " +
            "import net.minecraft.data.recipes.*; class View {}"
        project(criterion, criterion.replace(".criterion.", ".critereon."))
        untouched(criterion.replace("{}", "{ Object o = InventoryChangeTrigger.TriggerInstance.hasItems(); }"))
        untouched(criterion.replace("InventoryChangeTrigger", "StatePropertiesPredicate"))
    }

    @Test fun collapseNoStaticOrAmbiguousBinding() {
        for (other in listOf("static demo.Other.value", "$modern.*", "$target.*")) {
            untouched(subject.replace("package demo;", "package demo; import $other;"))
        }
        val one = subject.replace("import $modern.MinecartHopper;", "")
            .replace(" || value.getClass() == MinecartHopper.class", "")
        for (other in listOf("$modern.MinecartChest", "$target.MinecartChest", "demo.types.MinecartChest",
            "$modern.MinecartChest.Inner", "$target.MinecartChest.Inner")) {
            untouched(one.replace("package demo;", "package demo; import $other;"))
        }
        untouched(one.replace("final class View", "final class View<MinecartChest>"))
        untouched(one.replace("View {", "View { static class MinecartChest {}"))
        untouched(one.replace("View {", "View { static int MinecartChest;"))
        untouched(one.replace("View {", "View { static class net {}"))
        untouched(one.replace("View {", "View { static Object other = $modern.MinecartChest.class;"))
    }

    @Test fun classLiteralRequiresAClosedExactUse() {
        for (header in listOf("class View extends Foreign", "interface View extends IItemHandler", "interface View extends ResourceHandler<Payload>",
            "interface View extends net.neoforged.neoforge.items.IItemHandler, Custom", "class View implements Custom")) {
            untouched(subject.replace("final class View", header))
        }
        untouched(subject.replace("static boolean exact", "boolean exact"))
        untouched(subject.replace("==", "!="))
        untouched(subject.replace("value.getClass()", "alias.getClass()"))
        untouched(subject.replace("value.getClass()", "get(value)"))
        untouched(subject.replace("if (", "return ").replace(") return true;", ";").replace("return false;", ""))
        untouched(subject.replace("if (", "if (ready()) { if (").replace("return true;", "return true; }"))
    }

    @Test fun projectTypeOwnerAndForeignRootCannotOverrideBinding() {
        write(subject)
        val other = source.resolveSibling("Extra.java")
        for (declaration in listOf("class Extra { class MinecartChest {} }", "class net {}", "class Extra { interface ResourceHandler {} }")) {
            Files.writeString(other, "package demo; $declaration")
            untouched(subject)
        }
        for (pkg in listOf("net.minecraft.world.entity.vehicle", "net.neoforged.neoforge.items", "net.minecraft", "net")) {
            Files.writeString(other, "package $pkg; class Extra {}")
            untouched(subject)
        }
    }

    @Test fun noncanonicalSourcesAndOtherPackagesAreNotAProof() {
        val foreign = subject.replace(modern, "foreign.vehicle.minecart")
        untouched(foreign)
        untouched(subject.replace("package demo;", "package net.minecraft;"))
        untouched(subject.replace("import $modern.", "import $modern./*not a token span*/"))
        Files.writeString(source.resolveSibling("Foreign.kt"), "package demo")
        untouched(subject)
        untouched(foreign)
    }
}
