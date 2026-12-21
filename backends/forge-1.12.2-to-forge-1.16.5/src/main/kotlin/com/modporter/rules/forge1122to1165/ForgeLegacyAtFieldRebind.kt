package com.modporter.rules.forge1122to1165

/** Edits admitted Forge AT field tuples; never guesses SRG to Forge-added mapping. */
internal object ForgeLegacyAtFieldRebind {
    data class Field(val owner: String, val name: String, val descriptor: String)
    data class Name(val owner: String, val member: String)
    data class Binding(
        val sourceDirective: Name, val sourceField: Field, val target: Field,
        val beforeFlags: Int, val afterFlags: Int,
    )
    private val directive = Regex("""(?m)^([ \t]*)(public)([ \t]+)([^ \t\r\n#]+)([ \t]+)([^ \t\r\n#]+)([ \t]*(?:#[^\r\n]*)?)(\r?)$""")
    private val fq = Regex("""[A-Za-z_$][\w$]*(?:\.[A-Za-z_$][\w$]*)+""")
    private val fieldName = Regex("""[A-Za-z_$][\w$]*""")
    private const val FIELD_PUBLIC=1
    private const val FIELD_PRIVATE=2
    private const val FIELD_PROTECTED=4
    fun plan(text:String, toolBound:List<Binding>): String? {
        if (toolBound.isEmpty() || toolBound.map{it.sourceDirective}.toSet().size!=toolBound.size ||
            toolBound.map{it.target.owner to it.target.name}.toSet().size!=toolBound.size) return null
        if(toolBound.any { b ->
            b.sourceDirective.owner!=b.sourceField.owner || b.sourceField.descriptor!=b.target.descriptor ||
            b.sourceField.descriptor.isBlank() || !(b.target.owner.matches(fq) && b.target.name.matches(fieldName)) ||
            b.beforeFlags and 7 != FIELD_PRIVATE || b.afterFlags != (b.beforeFlags and
                (FIELD_PRIVATE or FIELD_PROTECTED).inv() or FIELD_PUBLIC)
        }) return null
        val map=toolBound.associateBy { it.sourceDirective }
        val seen=mutableSetOf<Name>()
        val matches=directive.findAll(text).toList()
        val valid=matches.filter { Name(it.groupValues[4],it.groupValues[6]) in map }
        if (valid.size!=map.size) return null
        var result=text
        for (m in valid.asReversed()) {
            val k=Name(m.groupValues[4],m.groupValues[6])
            val binding=map.getValue(k)
            if(!seen.add(k)) return null
            val g=m.groupValues
            val replacement=g[1]+g[2]+g[3]+binding.target.owner+g[5]+binding.target.name+g[7]+g[8]
            result=result.replaceRange(m.range,replacement)
        }
        return result
    }
}
