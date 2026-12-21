package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** A native-looking item frame is held, not auto-converted or treated as an authenticated codec. */
internal class Forge1122PacketItemWireGuard : ProjectScopedPass {
    override val name = "Forge 1.12.2 native item packet wire boundary"
    override val order = 42
    override val registeredRuleIds = setOf(RULE)
    override fun analyze(projectDir: Path) = scan(projectDir)
    override fun apply(projectDir: Path) = scan(projectDir)
    override fun finishProject(projectDir: Path) = Unit

    private fun scan(project: Path): PassResult {
        val notes=RuleExecution()
        val errors=mutableListOf<String>()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if(!Files.isDirectory(root,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
            require(root.toRealPath()==root)
            val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val files=Files.walk(root).use { it.filter { p ->
                Files.isRegularFile(p,NOFOLLOW_LINKS)&&p.fileName.toString().endsWith(".java")
            }.sorted().toList() }
            for(file in files) {
                val raw=Files.readString(file)
                if(METHODS.keys.none(raw::contains)||("PacketBuffer" !in raw&&"ByteBufUtils" !in raw)) continue
                val ast=parser.parse(raw)
                if(!ast.isSuccessful)continue
                val unit=ast.result.orElse(null)?:continue
                val imported=unit.imports.filter { !it.isStatic&&!it.isAsterisk }.map { it.nameAsString }
                val nested=unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
                val variableNames=unit.findAll(VariableDeclarator::class.java).map { it.nameAsString }.toSet()+
                    unit.findAll(Parameter::class.java).map { it.nameAsString }
                fun typesMatch(spelling:String,owner:String):Boolean {
                    val simple=owner.substringAfterLast('.')
                    return spelling==owner&&"net" !in nested&&imported.none { it.endsWith(".net") }||
                        spelling==simple&&simple !in nested&&owner in imported&&imported.none { it.endsWith("."+simple)&&it!=owner }
                }
                for(call in unit.findAll(MethodCallExpr::class.java)){
                    val count=METHODS[call.nameAsString]?:continue
                    if(call.typeArguments.isPresent)continue
                    var receiver=call.scope.orElse(null)
                    while(receiver is EnclosedExpr)receiver=receiver.inner
                    val packet=call.arguments.size==count && when(receiver){
                        is ObjectCreationExpr -> receiver.arguments.size==1&&!receiver.scope.isPresent&&!receiver.anonymousClassBody.isPresent&&
                            !receiver.typeArguments.isPresent&&!receiver.type.typeArguments.isPresent&&
                            typesMatch(receiver.type.nameWithScope,BUFFER)
                        is NameExpr -> {
                            val member=call.findAncestor(MethodDeclaration::class.java).orElse(null)
                            member!=null&&!call.findAncestor(LambdaExpr::class.java).isPresent&&member.parameters.any {
                                it.nameAsString==receiver.nameAsString&&!it.isVarArgs&&
                                    (it.type as? ClassOrInterfaceType)?.let { ty -> !ty.typeArguments.isPresent&&typesMatch(ty.nameWithScope,BUFFER) }==true
                            }
                        }
                        else -> false
                    }
                    val helper=receiver!=null&&call.arguments.size==count+1&&
                        "ByteBufUtils" !in variableNames&&"net" !in variableNames&&typesMatch(receiver.toString(),UTILS)
                    if(!packet&&!helper)continue
                    val line=call.begin.map { it.line }.orElse(1)
                    val owner=if(helper)"ByteBufUtils" else "PacketBuffer"
                    notes.match(RULE,file,line).refuse(
                        "$owner.${call.nameAsString} needs paired legacy item framing: " +
                            "1.12.2 used a signed-short item ID (empty -1); 1.16.5 uses a presence boolean. " +
                            "Preserve packet order and verify nonempty registry IDs, metadata and share-tag semantics."
                    )
                }
            }
        } catch(error:Exception){errors+=error.message?:error.javaClass.simpleName}
        return notes.recordIn(PassResult(name,emptyList(),errors=errors))
    }

    companion object {
        const val RULE="forge1122-1165.native-packet-item-wire-boundary"
        private const val BUFFER="net.minecraft.network.PacketBuffer"
        private const val UTILS="net.minecraftforge.fml.common.network.ByteBufUtils"
        private val METHODS=mapOf("readItemStack" to 0,"writeItemStack" to 1)
    }
}
