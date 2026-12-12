package com.modporter.rules.legacy

/**
 * Call templates and override bridges derived from the two SDKs for the 1.8 block-position refactor. A source
 * method qualifies when exactly one visible target method on the mapped owner has its name (or its SRG rename),
 * its return type and its parameters, except that
 *  - `int x, int y, int z` became one `BlockPos`,
 *  - `Block block, int meta` became an `IBlockState`, and so did a lone `int meta` of a block's own method,
 *  - `int side` became an `EnumFacing` (the shared 0..5 face index; any other value is the null direction), and
 *  - the target adds an `IBlockState` the caller reads from the world at that position, and
 *  - a `LinkedList`/`ArrayList` parameter widened to `List` (an override sees a list of that kind, and what it
 *    changed is written back).
 * Explicit rules always win; members whose ints mean something else (such as redstone sides) need one.
 */
internal class LegacyDerivedRules(
    private val source: LegacySdkIndex,
    private val target: LegacySdkIndex,
    private val mapDesc: (String) -> String
) {
    private sealed interface Term
    private data class Pass(val i: Int) : Term
    private data class Pos(val i: Int) : Term
    private data class BlockMeta(val block: Int, val meta: Int) : Term
    private data class OwnMeta(val meta: Int) : Term
    private data class Facing(val i: Int) : Term
    private data class WorldState(val world: Int, val pos: Int) : Term
    private data class Narrowed(val i: Int, val kind: String) : Term

    private class Match(val member: LegacySdkIndex.Member, val terms: List<Term>)

    fun call(owner: String, mappedOwner: String, name: String, params: String, ret: String, static: Boolean,
             renamed: String?): LegacyApiRules.Entry? {
        val blockReceiver = !static && source.isSubtype(owner, BLOCK)
        val match = find(mappedOwner, listOfNotNull(name, renamed), params, ret, static, blockReceiver, true) ?: return null
        val args = match.terms.map { term -> callArgument(term, match.terms) }
        val receiver = if (static) mappedOwner.replace('$', '.') else "\$r"
        return LegacyApiRules.Entry("call", "$owner#$name$params", emptyMap(),
            "$receiver.${match.member.name}(${args.joinToString(", ")})", 0)
    }

    /** The bridge members for a mod method overriding [owner]#[name], or null when no single target fits. */
    fun override(owner: String, mappedOwner: String, name: String, params: String, ret: String, renamed: String?,
                 annotations: List<String>): LegacyApiRules.Entry? {
        val match = find(mappedOwner, listOfNotNull(name, renamed), params, ret, false, true, false) ?: return null
        val member = match.member
        if (member.flags and FINAL != 0) return null
        val targetParams = split(member.params)
        val names = targetParams.indices.map { "a$it" }
        val sourceArgs = arrayOfNulls<String>(split(params).size)
        val before = ArrayList<String>()
        val after = ArrayList<String>()
        match.terms.forEachIndexed { j, term ->
            val p = names[j]
            when (term) {
                is Pass -> sourceArgs[term.i] = p
                is Pos -> { sourceArgs[term.i] = "$p.getX()"; sourceArgs[term.i + 1] = "$p.getY()"; sourceArgs[term.i + 2] = "$p.getZ()" }
                is BlockMeta -> { sourceArgs[term.block] = "$p.getBlock()"; sourceArgs[term.meta] = "$p.getBlock().getMetaFromState($p)" }
                is OwnMeta -> sourceArgs[term.meta] = "$p.getBlock().getMetaFromState($p)"
                is Facing -> sourceArgs[term.i] = "\$C.LegacyDirections.ordinal($p)"
                is WorldState -> Unit
                is Narrowed -> {
                    val kind = NARROWED.getValue(term.kind)
                    before += "java.util.${kind} ${p}Legacy = \$C.LegacyLists.${kind.replaceFirstChar { it.lowercase() }}($p);"
                    after += "\$C.LegacyLists.writeBack($p, ${p}Legacy);"
                    sourceArgs[term.i] = "${p}Legacy"
                }
            }
        }
        if (sourceArgs.any { it == null }) return null
        val visibility = if (member.flags and PUBLIC != 0) "public" else "protected"
        val returnType = javaType(member.desc.substringAfter(')'))
        val declared = targetParams.indices.joinToString(", ") { "${javaType(targetParams[it])} ${names[it]}" }
        val call = "\$self(${sourceArgs.joinToString(", ")})"
        val statements = when {
            returnType == "void" -> before + "$call;" + after
            after.isEmpty() -> before + "return $call;"
            else -> before + "$returnType legacyResult = $call;" + after + "return legacyResult;"
        }
        val body = (annotations + "@Override" + "$visibility $returnType ${member.name}($declared) {" +
            statements.map { "    $it" } + "}").joinToString("\n")
        return LegacyApiRules.Entry("override", "$owner#$name$params", emptyMap(), body, 0)
    }

    /**
     * Whether a source renderer constructor became one taking the render manager first: target renderers receive
     * it when constructed, source renderers when registered.
     */
    fun prependsRenderManager(mappedOwner: String, params: String): Boolean {
        if (!target.has(mappedOwner) || !target.isSubtype(mappedOwner, RENDER)) return false
        val wanted = listOf(RENDER_MANAGER) + split(mapDesc(params))
        return target.declaredMethods(mappedOwner).count { it.name == "<init>" && it.isVisible && split(it.params) == wanted } == 1
    }

    private fun find(mappedOwner: String, names: List<String>, params: String, ret: String, static: Boolean,
                     blockReceiver: Boolean, calling: Boolean): Match? {
        if (!target.has(mappedOwner)) return null
        val sourceTypes = split(mapDesc(params))
        val mappedRet = mapDesc("()$ret").substringAfter(')')
        val seen = HashSet<String>()
        val matches = target.ancestors(mappedOwner).flatMap { target.declaredMethods(it) }
            .filter { it.name in names && it.isVisible && it.isStatic == static && seen.add(it.name + it.params) }
            .filter { it.desc.substringAfter(')') == mappedRet || calling && mappedRet == "V" }
            .mapNotNull { member ->
                align(sourceTypes, split(member.params), 0, 0, blockReceiver, calling, emptyList())?.let { Match(member, it) }
            }
            // Same-shape members are not derived: they are either found directly or renamed.
            .filter { match -> match.terms.any { it !is Pass } }
        return matches.singleOrNull()
    }

    private fun align(s: List<String>, t: List<String>, i: Int, j: Int, blockReceiver: Boolean, calling: Boolean,
                      done: List<Term>): List<Term>? {
        if (j == t.size) return if (i == s.size) done else null
        val want = t[j]
        fun next(term: Term, consumed: Int) = align(s, t, i + consumed, j + 1, blockReceiver, calling, done + term)
        if (i < s.size && assignable(s[i], want, calling)) next(Pass(i), 1)?.let { return it }
        if (want == BLOCK_POS && i + 2 < s.size && s[i] == "I" && s[i + 1] == "I" && s[i + 2] == "I") {
            next(Pos(i), 3)?.let { return it }
        }
        if (want == STATE) {
            if (i + 1 < s.size && s[i] == "L$BLOCK_DESC;" && s[i + 1] == "I") next(BlockMeta(i, i + 1), 2)?.let { return it }
            if (blockReceiver && i < s.size && s[i] == "I") next(OwnMeta(i), 1)?.let { return it }
            val world = done.indices.lastOrNull { done[it] is Pass && t[it] in WORLDS }
            val pos = done.indices.lastOrNull { done[it] is Pos }
            if (world != null && pos != null) next(WorldState(world, pos), 0)?.let { return it }
        }
        if (want == FACING && i < s.size && s[i] == "I") next(Facing(i), 1)?.let { return it }
        if (!calling && i < s.size && s[i] in NARROWED && want in WIDER_LISTS) next(Narrowed(i, s[i]), 1)?.let { return it }
        return null
    }

    private fun assignable(from: String, to: String, calling: Boolean): Boolean {
        if (from == to) return true
        if (!calling || !from.startsWith("L") || !to.startsWith("L")) return false
        if (from in NARROWED && to in WIDER_LISTS) return true
        val a = from.substring(1, from.length - 1).replace('/', '.')
        val b = to.substring(1, to.length - 1).replace('/', '.')
        return target.has(a) && target.isSubtype(a, b)
    }

    private fun callArgument(term: Term, terms: List<Term>): String = when (term) {
        is Pass -> "\$${term.i}"
        is Pos -> "new net.minecraft.util.BlockPos(\$${term.i}, \$${term.i + 1}, \$${term.i + 2})"
        is BlockMeta -> "\$${term.block}.getStateFromMeta(\$${term.meta})"
        is OwnMeta -> "\$r.getStateFromMeta(\$${term.meta})"
        is Facing -> "\$C.LegacyDirections.getOrientation(\$${term.i})"
        is WorldState -> callArgument(terms[term.world], terms) + ".getBlockState(" + callArgument(terms[term.pos], terms) + ")"
        is Narrowed -> "\$${term.i}"
    }

    companion object {
        private const val BLOCK = "net.minecraft.block.Block"
        private const val RENDER = "net.minecraft.client.renderer.entity.Render"
        private const val RENDER_MANAGER = "Lnet/minecraft/client/renderer/entity/RenderManager;"
        const val RENDER_MANAGER_VALUE = "net.minecraft.client.Minecraft.getMinecraft().getRenderManager()"
        private const val BLOCK_DESC = "net/minecraft/block/Block"
        private const val BLOCK_POS = "Lnet/minecraft/util/BlockPos;"
        private const val STATE = "Lnet/minecraft/block/state/IBlockState;"
        private const val FACING = "Lnet/minecraft/util/EnumFacing;"
        private val NARROWED = mapOf("Ljava/util/LinkedList;" to "LinkedList", "Ljava/util/ArrayList;" to "ArrayList")
        private val WIDER_LISTS = setOf("Ljava/util/List;", "Ljava/util/Collection;")
        private val WORLDS = setOf("Lnet/minecraft/world/World;", "Lnet/minecraft/world/IBlockAccess;")
        private const val PUBLIC = 0x0001
        private const val FINAL = 0x0010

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
