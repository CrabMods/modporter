package com.modporter.rules.backport

import com.modporter.rules.backport.dependencies.JeiDependencyRoles
import com.modporter.rules.backport.dependencies.JeiDependencyRoles.Edge
import com.modporter.rules.backport.dependencies.JeiDependencyRoles.Scope
import com.modporter.rules.backport.dependencies.JeiGradleSourceRoles
import java.nio.file.Path

/** Translate the proven target release's own mandatory edge, not the
 * consuming mod's optional relationship to that release. */
internal object Forge1192JeiRuntime {
    private const val TARGET = "11.81.0.1103"
    private val direct = Regex("""(compileOnly|runtimeOnly)[ \t]+fg\.deobf\("mezz\.jei:jei-\$\{(mcversion|mc_version|minecraft_version)}-(common-api|forge-api|forge):\$\{jei_version}"\)""")
    private val paired = Regex("""(runtimeOnly )?compileOnly\(fg\.deobf\("mezz\.jei:jei-\$\{(mcversion|mc_version|minecraft_version)}-(common-api|forge-api|forge):\$\{project\.jei_version}"\)\)""")
    private data class Binding(val start: Int, val key: String, val edge: Edge)

    fun plan(root: Path, g: String, p: String, version: String, start: Int): Triple<IntRange, String, String>? {
        require(version in setOf("15.2.0.22", TARGET) && '\\' !in p)
        require(Forge1192GroovyLayout.singleProject(root))
        val lines = Forge1192GroovyLayout.dependencyLines(g, start)
        val historical = version == TARGET && JeiGradleSourceRoles.isExactTarget(g, p)
        val active = lines.filter { (_, s) -> "mezz.jei:" in s || "jei_version" in s }
        val bindings = active.map { (at, s) ->
            val m = requireNotNull((if (historical) paired else direct).matchEntire(s))
            val (_, key, role) = m.destructured
            val scope = when {
                historical && m.groupValues[1].isNotEmpty() -> Scope.COMPILE_AND_DEV_RUNTIME
                !historical && m.groupValues[1] == "runtimeOnly" -> Scope.RUNTIME_ONLY
                else -> Scope.COMPILE_ONLY
            }
            Binding(at, key, Edge("mezz.jei", "jei-1.19.2-$role", TARGET, scope))
        }
        val key = requireNotNull(bindings.map { it.key }.distinct().singleOrNull())
        val decl = Regex("""$key(?:[ \t:=].*)?""")
        val mc = requireNotNull(p.lineSequence().map(String::trim).filter(decl::matches).singleOrNull())
        require(mc.matches(Regex("""$key[ \t]*=[ \t]*1\.(?:20\.1|19\.2)""")))
        val required = JeiDependencyRoles.requiredRuntime(bindings.map { it.edge })
        if (required.isEmpty()) return null
        val extra = required.single()
        require(extra.scope() == Scope.RUNTIME_ONLY)
        val call = "runtimeOnly fg.deobf(\"${extra.group()}:${extra.artifact()}:${extra.version()}\")"
        val supplied = lines.filter { (_, s) -> "net.mezzdev.config" in s || "mezz_config" in s }
        // An uninspected runtime producer could supply a second version.
        val producer = Regex("""(?:runtimeOnly|implementation|api)[ (\t].*""")
        val extraRuntime = lines.filter { (_, s) -> producer.matches(s) }
        require(extraRuntime.all { it in active || it in supplied })
        if (supplied.isNotEmpty()) {
            require(supplied.size == 1 && supplied.single().second == call)
            return null
        }
        val line = bindings.single { it.edge.scope() != Scope.COMPILE_ONLY }
        val indent = g.substring(g.lastIndexOf('\n', line.start) + 1, line.start)
        require(indent.all { it == ' ' || it == '\t' })
        val end = g.indexOf('\n', line.start)
        require(end > line.start)
        val cut = if (g[end - 1] == '\r') end - 1 else end
        val lineBreak = g.substring(cut, end + 1)
        return Triple(cut until cut, lineBreak + indent + call, "jei-required-dev-runtime")
    }
}
