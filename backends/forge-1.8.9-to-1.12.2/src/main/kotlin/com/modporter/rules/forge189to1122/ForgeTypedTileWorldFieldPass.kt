package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

internal class ForgeTypedTileWorldFieldPass(inputs: Path) :
    ForgeTypedRegistryFieldPass(
        inputs, TypedRegistryFieldSchema(owner,"",emptyList()), profile, explicitPlanner=::prepare,
        explicitDescription = "Rename only inherited native TileEntity world reads" to
            "The pinned compilers bind the protected mutable World field and preserve its receiver without introducing a virtual getter."
    ) {
    companion object {
        const val profile = "forge1122-typed-tile-world-field-v1"
        private const val owner = "net.minecraft.tileentity.TileEntity"
        private const val world = "net.minecraft.world.World"
        private data class Site(val offset:Int,val end:Int,val line:Int,val receiver:String)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(src.values.none{"\\u" in it}) { "Escaped Java is outside the tile-world field proof" }
            val before=try {
                p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),"worldObj")}}
            }catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.isNotEmpty()}
            require(!write || before.size<=1) { "Tile-world field writes one edited Java unit only" }
            if(before.isEmpty())return emptyList()
            val staged=src.toMutableMap()
            val expected=before.mapValues{(file,sites)->
                val sorted=sites.sortedBy(Site::end)
                staged[file]=StringBuilder(src.getValue(file)).apply {
                    sorted.asReversed().forEach{replace(it.end-8,it.end,"world")}
                }.toString()
                sorted.mapIndexed{i,s->s.offset-i*3 to s.receiver}
            }
            p.analyze(staged,listOf(target),"target"){g->
                g.filter{it.file in expected}.forEach{
                    val actual=inspect(it,staged.getValue(it.file),"world").sortedBy(Site::end).associate{site->site.offset to site.receiver}
                    require(expected.getValue(it.file).all{(start,kind)->actual[start]==kind}) {
                        "Staged TileEntity field is not the same native protected World read (field_145850_b)"
                    }
                }
            }
            return before.map{(f,s)->ForgeTypedRegistryFieldPlanner.Prepared(f,staged.getValue(f),s.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,s:String,fieldName:String):List<Site> = with(g) {
            val sites=mutableListOf<Site>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),why)
            fun stock(type:Element?,qualified:String)=type is TypeElement && type.qualifiedName.contentEquals(qualified) && trees.getPath(type)==null
            fun writeContext(t:Tree,p:TreePath):Boolean {
                var ref=t;var path=p.parentPath
                while(path?.leaf is ParenthesizedTree){ref=path.leaf;path=path.parentPath}
                return when(val parent=path?.leaf) {
                    is AssignmentTree -> parent.variable===ref
                    is CompoundAssignmentTree -> parent.variable===ref
                    is UnaryTree -> parent.expression===ref && parent.kind in setOf(Tree.Kind.POSTFIX_DECREMENT,
                        Tree.Kind.POSTFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT,Tree.Kind.PREFIX_INCREMENT)
                    else -> false
                }
            }
            object:TreePathScanner<Unit,Unit>(){
                private fun inspectField(t:Tree,receiver:ExpressionTree?){
                    val p=currentPath
                    val e=trees.getElement(p) as? VariableElement ?: return
                    if(e.kind!=ElementKind.FIELD || !e.simpleName.contentEquals(fieldName) || !stock(e.enclosingElement,owner))return
                    if(e.modifiers!=setOf(Modifier.PROTECTED) || e.asType().toString()!=world || writeContext(t,p))
                        hold(t,"Only reads of the exact protected native TileEntity.World slot are admitted")
                    val scopeClass=generateSequence(p.parentPath){it.parentPath}.firstOrNull{it.leaf is ClassTree}
                    val scopeType=scopeClass?.let(trees::getElement) as? TypeElement
                    if(generateSequence(scopeType){ (it.superclass as? DeclaredType)?.asElement() as? TypeElement }
                        .none{stock(it,owner)})
                        hold(t,"The field read must belong to the current TileEntity receiver, not an enclosing captured receiver")
                    val role=when {
                        receiver==null -> "implicit this"
                        receiver is IdentifierTree && receiver.name.contentEquals("this") -> "explicit this"
                        receiver is IdentifierTree && receiver.name.contentEquals("super") -> "super"
                        else -> hold(t,"Borrowed or qualified receivers are outside the native tile-world field scope")
                    }
                    val start=a(t);val end=b(t)
                    if(start<0 || end !in (start+fieldName.length)..s.length ||
                        s.substring(end-fieldName.length,end)!=fieldName)
                        hold(t,"Cannot edit the exact bound TileEntity field token")
                    sites+=Site(start,end,ln(t),role)
                }
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){
                    inspectField(t,null);super.visitIdentifier(t,u)
                }
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){
                    inspectField(t,t.expression);super.visitMemberSelect(t,u)
                }
            }.scan(unit,null)
            return sites
        }
    }
}
