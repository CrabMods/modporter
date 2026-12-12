package com.modporter.rules.legacy

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.TryStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/** Repair a paired deflate frame in target SDK sources before compiling the dependency.
 * A fixed-width receiver and a variable-width sender disagree. The target PacketBuffer
 * also prefixes writeByteArray with another length, unlike the original byte stream.
 * Only a proven pair is changed. Incomplete or unrelated codecs are left untouched.
 */
internal object LegacyCompressedFrames {
    private val encoderShape = Regex(
        """readerIndex\(1\);int(\w+)=readableBytes\(\);(\w+)\.setInput\(array\(\),readerIndex\(\),\1\);""" +
        """\2\.finish\(\);byte\[\](\w+)=newbyte\[\1\];int(\w+)=\2\.deflate\(\3\);""" +
        """if\(\4>=\1-5\|\|!\2\.finished\(\)\)\{return;\}clear\(\);""" +
        """writeByte\((\w+)\|(?:0x80|128)\);writeVarInt\(\1\);writeByteArray\(\3\);"""
    )
    private val decoderShape = Regex(
        """int(\w+)=readInt\(\);byte\[\](\w+)=newbyte\[\1\];""" +
        """(\w+)\.setInput\(array\(\),readerIndex\(\),readableBytes\(\)\);""" +
        """\3\.inflate\(\2\);clear\(\);writeByteArray\(\2\);"""
    )

    private data class Side(val block: TryStmt, val vars: List<String>)

    private fun side(method: MethodDeclaration, type: String, shape: Regex): Side? {
        if (!method.isPrivate || !method.type.isVoidType || method.parameters.isNotEmpty()) return null
        val body = method.body.orElse(null)?.statements ?: return null
        if (body.size != 2) return null
        val block = body[1] as? TryStmt ?: return null
        val compact = block.tryBlock.statements.joinToString("") {
            it.toString(com.github.javaparser.printer.configuration.PrettyPrinterConfiguration()
                .setPrintComments(false)).filterNot(Char::isWhitespace)
        }
        val vars = shape.matchEntire(compact)?.groupValues ?: return null
        val name = if (type == "Inflater") vars[3] else vars[2]
        if (body[0].toString().filterNot(Char::isWhitespace) != "$type$name=new$type();") return null
        if (block.finallyBlock.orElse(null)?.findAll(MethodCallExpr::class.java)?.none { it.toString() == "$name.end()" } != false) return null
        return Side(block,vars)
    }

    fun rewrite(source: String): String {
        if (!listOf("Inflater","Deflater","writeByteArray","writeVarInt","PacketBuffer").all { it in source }) return source
        val cu = StaticJavaParser.parse(source)
        val imports = cu.imports.map { it.nameAsString }.toSet()
        if (!imports.containsAll(setOf("net.minecraft.network.PacketBuffer","java.util.zip.Inflater","java.util.zip.Deflater"))) return source
        val owner = cu.types.filterIsInstance<com.github.javaparser.ast.body.ClassOrInterfaceDeclaration>()
            .singleOrNull { it.extendedTypes.singleOrNull()?.nameAsString == "PacketBuffer" } ?: return source
        if (owner.methods.any { it.nameAsString in setOf("writeByteArray","writeBytes","readInt") }) return source
        val encoder = owner.methods.mapNotNull { side(it,"Deflater",encoderShape) }.singleOrNull() ?: return source
        val decoder = owner.methods.mapNotNull { side(it,"Inflater",decoderShape) }.singleOrNull() ?: return source
        val names = listOf("modporterFrame","modporterChunk","modporterCount","modporterInput")
        if (names.any { it in source }) return source
        LexicalPreservingPrinter.setup(cu)
        val calls = encoder.block.tryBlock.findAll(MethodCallExpr::class.java)
        calls.single { it.nameAsString == "writeVarInt" }.setName("writeInt")
        val output = calls.single { it.nameAsString == "writeByteArray" }
        output.setName("writeBytes")
        output.addArgument("0")
        output.addArgument(encoder.vars[4])
        val size = decoder.vars[1]
        val inflater = decoder.vars[3]
        // Never allocate from an unverified size prefix. Read actual compressed bytes
        // and check both the terminator and the restored length before committing data.
        decoder.block.setTryBlock(StaticJavaParser.parseBlock("""{
            int $size = readInt();
            if ($size < 0) throw new java.util.zip.DataFormatException("Negative packet length");
            byte[] modporterInput = new byte[readableBytes()];
            getBytes(readerIndex(), modporterInput);
            $inflater.setInput(modporterInput);
            java.io.ByteArrayOutputStream modporterFrame = new java.io.ByteArrayOutputStream();
            byte[] modporterChunk = new byte[8192];
            while (!$inflater.finished()) {
                int modporterCount = $inflater.inflate(modporterChunk);
                if ((modporterCount == 0 && !$inflater.finished()) || modporterCount > $size - modporterFrame.size())
                    throw new java.util.zip.DataFormatException("Invalid compressed packet");
                modporterFrame.write(modporterChunk, 0, modporterCount);
            }
            if (modporterFrame.size() != $size || $inflater.getRemaining() != 0)
                throw new java.util.zip.DataFormatException("Wrong packet length");
            clear();
            writeBytes(modporterFrame.toByteArray());
        }"""))
        val result = LexicalPreservingPrinter.print(cu)
        StaticJavaParser.parse(result)
        return result
    }

    /** Dedicated, offline source-to-source entry point for separately built SDK artifacts. */
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 2) { "Expected original Java file and a new output file" }
        val input = Files.readString(Path.of(args[0]))
        val result = rewrite(input)
        require(result != input && rewrite(result) == result) { "No matching paired compression protocol" }
        Files.writeString(Path.of(args[1]),result,StandardOpenOption.CREATE_NEW)
    }
}
