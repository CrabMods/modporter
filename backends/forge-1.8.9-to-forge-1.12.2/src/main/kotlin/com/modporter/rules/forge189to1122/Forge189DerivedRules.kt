package com.modporter.rules.forge189to1122

/**
 * Derives unambiguous call and override bridges directly from the binary 1.8.9 -> 1.12.2 SDK shapes:
 *  - `ItemStack` arguments/returns handled consistently when nullable
 *  - `EnumHand` appended to Block/Item callbacks when 1.12.2 added `EnumHand` at the end
 *  - `LinkedList` / `ArrayList` widened to `List` / `Collection` / `NonNullList`
 *  - Extra trailing `float partialTicks` on client Gui/Render methods
 */
internal class Forge189DerivedRules(
    private val source: Forge189SdkIndex,
    private val target: Forge189SdkIndex,
    private val mapDesc: (String) -> String
) {
    private sealed interface Term
    private data class Pass(val i: Int) : Term
    private data class DefaultHand(val dummy: Boolean = true) : Term
    private data class ZeroFloat(val dummy: Boolean = true) : Term

    private class Match(val member: Forge189SdkIndex.Member, val terms: List<Term>)

    fun call(
        owner: String,
        mappedOwner: String,
        name: String,
        params: String,
        ret: String,
        static: Boolean,
        renamed: String?
    ): Forge189ApiRules.Entry? {
        val match = find(mappedOwner, listOfNotNull(name, renamed), params, ret, static, calling = true) ?: return null
        val args = match.terms.map { term ->
            when (term) {
                is Pass -> "\$${term.i}"
                is DefaultHand -> "net.minecraft.util.EnumHand.MAIN_HAND"
                is ZeroFloat -> "0.0F"
            }
        }
        val receiver = if (static) mappedOwner.replace('$', '.') else "\$r"
        return Forge189ApiRules.Entry(
            "call", "$owner#$name$params", emptyMap(),
            "$receiver.${match.member.name}(${args.joinToString(", ")})", 0
        )
    }

    fun override(
        owner: String,
        mappedOwner: String,
        name: String,
        params: String,
        ret: String,
        renamed: String?,
        annotations: List<String>
    ): Forge189ApiRules.Entry? {
        val match = find(mappedOwner, listOfNotNull(name, renamed), params, ret, static = false, calling = false) ?: return null
        val member = match.member
        if (member.isFinal) return null
        val targetParams = split(member.params)
        val names = targetParams.indices.map { "a$it" }
        val sourceArgs = arrayOfNulls<String>(split(params).size)
        match.terms.forEachIndexed { j, term ->
            if (term is Pass) sourceArgs[term.i] = names[j]
        }
        if (sourceArgs.any { it == null }) return null
        val visibility = if (member.isPublic) "public" else "protected"
        val returnType = javaType(member.desc.substringAfter(')'))
        val declared = targetParams.indices.joinToString(", ") { "${javaType(targetParams[it])} ${names[it]}" }
        val call = "\$self(${sourceArgs.joinToString(", ")})"
        val bodyLine = if (returnType == "void") "    $call;" else "    return $call;"
        val body = (annotations + "@Override" + "$visibility $returnType ${member.name}($declared) {" + bodyLine + "}").joinToString("\n")
        return Forge189ApiRules.Entry("override", "$owner#$name$params", emptyMap(), body, 0)
    }

    private fun find(
        mappedOwner: String,
        names: List<String>,
        params: String,
        ret: String,
        static: Boolean,
        calling: Boolean
    ): Match? {
        if (!target.has(mappedOwner)) return null
        val sourceTypes = split(mapDesc(params))
        val mappedRet = mapDesc("()$ret").substringAfter(')')
        val seen = HashSet<String>()
        val matches = target.ancestors(mappedOwner).flatMap { target.declaredMethods(it) }
            .filter { it.name in names && it.isVisible && it.isStatic == static && seen.add(it.name + it.params) }
            .filter { it.desc.substringAfter(')') == mappedRet || calling && mappedRet == "V" }
            .mapNotNull { member ->
                align(sourceTypes, split(member.params), 0, 0, calling, emptyList())?.let { Match(member, it) }
            }
            .filter { match -> match.terms.any { it !is Pass } }
        return matches.singleOrNull()
    }

    private fun align(s: List<String>, t: List<String>, i: Int, j: Int, calling: Boolean, done: List<Term>): List<Term>? {
        if (j == t.size) return if (i == s.size) done else null
        val want = t[j]
        fun next(term: Term, consumed: Int) = align(s, t, i + consumed, j + 1, calling, done + term)
        if (i < s.size && assignable(s[i], want, calling)) next(Pass(i), 1)?.let { return it }
        if (want == ENUM_HAND && (!calling || i == s.size || s[i] != ENUM_HAND)) {
            next(DefaultHand(), 0)?.let { return it }
        }
        if (!calling && want == "F" && j == t.lastIndex && i == s.size) {
            next(ZeroFloat(), 0)?.let { return it }
        }
        return null
    }

    private fun assignable(from: String, to: String, calling: Boolean): Boolean {
        if (from == to) return true
        if (!calling || !from.startsWith("L") || !to.startsWith("L")) return false
        val a = from.substring(1, from.length - 1).replace('/', '.')
        val b = to.substring(1, to.length - 1).replace('/', '.')
        return target.has(a) && target.isSubtype(a, b)
    }

    companion object {
        private const val ENUM_HAND = "Lnet/minecraft/util/EnumHand;"

        fun split(params: String): List<String> {
            val out = ArrayList<String>()
            var i = params.indexOf('(') + 1
            val end = params.indexOf(')').let { if (it < 0) params.length else it }
            while (i < end) {
                val start = i
                while (params[i] == '[') i++
                i = if (params[i] == 'L') params.indexOf(';', i) + 1 else i + 1
                out += params.substring(start, i)
            }
            return out
        }

        fun javaType(desc: String): String = when {
            desc.startsWith("[") -> javaType(desc.substring(1)) + "[]"
            desc.startsWith("L") -> desc.substring(1, desc.length - 1).replace('/', '.').replace('$', '.')
            else -> when (desc) {
                "I" -> "int"; "J" -> "long"; "S" -> "short"; "B" -> "byte"; "C" -> "char"
                "Z" -> "boolean"; "F" -> "float"; "D" -> "double"; "V" -> "void"
                else -> error("bad descriptor $desc")
            }
        }
    }
}
