package com.modporter.rules.neoforge2612tofabric2612

import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import javassist.bytecode.ClassFile
import javassist.bytecode.CodeAttribute
import javassist.bytecode.Opcode

/** A deliberately narrow, literal selector contract. No name-only, hierarchy or arity guesses. */
internal object MixinProof {
    private fun Expression.literal() = (this as? StringLiteralExpr)?.asString()
        ?: error("Expected a literal selector")

    private fun Expression.items(): List<Expression> =
        if (this is ArrayInitializerExpr) values.toList() else listOf(this)

    private fun AnnotationExpr.attributes(): Map<String, Expression> = when (this) {
        is SingleMemberAnnotationExpr -> mapOf("value" to memberValue)
        is NormalAnnotationExpr -> pairs.associate { it.nameAsString to it.value }.also { require(it.size == pairs.size) }
        else -> error("Unspecified injector")
    }

    private fun Map<String, Expression>.count(key: String, default: Int): Int {
        val raw = get(key)?.toString() ?: return default
        require(raw.matches(Regex("0|[1-9][0-9]*")))
        return raw.toInt()
    }

    fun verify(injector: AnnotationExpr, owner: ClassFile): Boolean = runCatching {
        val args = injector.attributes()
        require(injector.nameAsString.substringAfterLast('.') == "Inject")
        require(args.keys.all { it in setOf("method", "at", "require", "allow", "expect", "cancellable", "remap") })
        val methods = args.getValue("method").items().map { it.literal() }
        require(methods.isNotEmpty() && methods.distinct().size == methods.size)
        val at = args.getValue("at").items().single() as AnnotationExpr
        require(at.nameAsString.substringAfterLast('.') == "At")
        val site = at.attributes()
        require(site.keys.all { it in setOf("value", "target", "ordinal", "remap") })
        val kind = site.getValue("value").literal()
        val member = site["target"]?.literal()
        val ordinal = site.count("ordinal", -1)
        require((kind in setOf("INVOKE", "FIELD")) == (member != null))
        require(kind !in setOf("HEAD", "TAIL") || ordinal == -1)
        val min = args.count("require", 1)
        val max = args.count("allow", Int.MAX_VALUE)
        val expected = args.count("expect", -1)
        require(min > 0 && max >= min)
        val prefix = "L" + owner.name.replace('.', '/') + ";"
        val selectors = methods.map { it.removePrefix(prefix) }
        require(selectors.distinct().size == methods.size)
        var total = 0
        for (selector in selectors) {
            require('*' !in selector && '(' in selector && !selector.startsWith("<"))
            val method = owner.methods.single { it.name + it.descriptor == selector }
            val hits = countSites(requireNotNull(method.codeAttribute), kind, member)
            require(hits > 0 && ordinal < hits)
            total = Math.addExact(total, if (ordinal < 0) hits else 1)
        }
        total in min..max && (expected < 0 || total == expected)
    }.getOrDefault(false)

    private fun countSites(code: CodeAttribute, kind: String, member: String?): Int {
        val instructions = code.iterator()
        val pool = code.constPool
        var count = 0
        while (instructions.hasNext()) {
            val pos = instructions.next()
            val opcode = instructions.byteAt(pos)
            when (kind) {
                "HEAD" -> return 1
                "TAIL", "RETURN" -> if (opcode in Opcode.IRETURN..Opcode.RETURN) count++
                "INVOKE" -> if (opcode in Opcode.INVOKEVIRTUAL..Opcode.INVOKEINTERFACE) {
                    val index = instructions.u16bitAt(pos + 1)
                    val ref = if (pool.getTag(index) == javassist.bytecode.ConstPool.CONST_InterfaceMethodref) {
                        "L" + pool.getInterfaceMethodrefClassName(index).replace('.', '/') + ";" +
                            pool.getInterfaceMethodrefName(index) + pool.getInterfaceMethodrefType(index)
                    } else {
                        "L" + pool.getMethodrefClassName(index).replace('.', '/') + ";" +
                            pool.getMethodrefName(index) + pool.getMethodrefType(index)
                    }
                    if (ref == member) count++
                }
                "FIELD" -> if (opcode in Opcode.GETSTATIC..Opcode.PUTFIELD) {
                    val index = instructions.u16bitAt(pos + 1)
                    val ref = "L" + pool.getFieldrefClassName(index).replace('.', '/') + ";" +
                        pool.getFieldrefName(index) + ":" + pool.getFieldrefType(index)
                    if (ref == member) count++
                }
                else -> error("Unproven injection point")
            }
        }
        return if (kind == "TAIL") minOf(1, count) else count
    }
}
