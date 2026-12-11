package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*

internal class ForgeTypedDyePaletteReadPass(inputs: Path) : ForgeTypedRegistryFieldPass(
    inputs, TypedRegistryFieldSchema(owner,"",emptyList()), profile, explicitPlanner=::prepare,
    explicitDescription="Preserve direct primitive reads from the original vanilla dye palette table" to
        "Both compilers bind the same int-array storage role without copying, replacing or changing index evaluation."
) {
    companion object {
        const val profile="forge1122-typed-native-dye-palette-reads-v1"
        private const val owner="net.minecraft.item.ItemDye"
        private const val legacy="dyeColors"
        private const val replacement="DYE_COLORS"
        private data class Site(val end:Int,val line:Int,val role:String)

        private fun prepare(p:ForgeTypedRegistryFieldPlanner,src:Map<Path,String>,old:Path,target:Path,write:Boolean):
            List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(src.values.none{"\\u" in it}) { "Escaped Java is outside the dye-palette rule" }
            val before=try {
                p.analyze(src,listOf(old),"old"){g->g.associate{it.file to inspect(it,src.getValue(it.file),legacy)}}
            } catch(e:ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try{p.analyze(src,listOf(target),"target"){}}
                catch(_:ForgeTypedRegistryFieldPlanner.AttributionFailure){throw e}
                return emptyList()
            }.filterValues{it.isNotEmpty()}
            if(before.isEmpty())return emptyList()
            require(!write || before.size==1) { "Dye palette writes require one verified Java unit" }
            val staged=src.toMutableMap()
            val expected=before.mapValues{(f,sites)->
                val ordered=sites.sortedBy(Site::end)
                staged[f]=StringBuilder(src.getValue(f)).apply {
                    ordered.asReversed().forEach{replace(it.end-legacy.length,it.end,replacement)}
                }.toString()
                ordered.mapIndexed{i,site->site.end+(i+1)*(replacement.length-legacy.length) to site.role}
            }
            p.analyze(staged,listOf(target),"target"){g->
                g.filter{it.file in expected}.forEach{
                    val actual=inspect(it,staged.getValue(it.file),replacement).associate{s->s.end to s.role}
                    require(expected.getValue(it.file).all{(end,role)->actual[end]==role}) {
                        "Staged dye palette does not bind the same stock primitive read (field_150922_c)"
                    }
                }
            }
            return before.map{(f,sites)->ForgeTypedRegistryFieldPlanner.Prepared(f,staged.getValue(f),sites.map(Site::line))}
        }

        private fun inspect(g:ForgeTypedRegistryFieldPlanner.Scope,text:String,name:String):List<Site> = with(g) {
            val sites=mutableListOf<Site>()
            fun a(t:Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
            fun b(t:Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
            fun ln(t:Tree)=unit.lineMap.getLineNumber(a(t).toLong()).toInt()
            fun hold(t:Tree,why:String):Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,ln(t),why)
            fun stock(e:Element?)=e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e)==null
            fun palette(path:TreePath):Boolean {
                val e=trees.getElement(path) as? VariableElement ?: return false
                return e.kind==ElementKind.FIELD && e.simpleName.contentEquals(name) && stock(e.enclosingElement)
            }
            fun written(t:Tree,parent:TreePath?):Boolean {
                var u=t;var p=parent
                while(p?.leaf is ParenthesizedTree){u=p.leaf;p=p.parentPath}
                return when(val d=p?.leaf) {
                    is AssignmentTree -> d.variable===u
                    is CompoundAssignmentTree -> d.variable===u
                    is UnaryTree -> d.expression===u && d.kind in setOf(Tree.Kind.POSTFIX_INCREMENT,
                        Tree.Kind.POSTFIX_DECREMENT,Tree.Kind.PREFIX_INCREMENT,Tree.Kind.PREFIX_DECREMENT)
                    else -> false
                }
            }
            object:TreePathScanner<Unit,Unit>() {
                override fun visitIdentifier(t:IdentifierTree,u:Unit?){
                    if(palette(currentPath))hold(t,"Dye palette reads require the explicit native ItemDye type qualifier")
                    super.visitIdentifier(t,u)
                }
                override fun visitMemberSelect(t:MemberSelectTree,u:Unit?){
                    val p=currentPath
                    if(palette(p)){
                        val e=trees.getElement(p) as VariableElement
                        if(e.asType().toString()!="int[]" || e.modifiers!=setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL) ||
                            !stock(trees.getElement(TreePath(p,t.expression))))
                            hold(t,"Dye palette qualifier may not be evaluated or select a different table")
                        val parent=p.parentPath
                        val role=when(val op=parent?.leaf) {
                            is ArrayAccessTree -> if(op.expression===t && !written(op,parent.parentPath)) "element"
                                else hold(t,"Dye palette writes and non-receiver array uses are outside the profile")
                            is MemberSelectTree -> if(op.expression===t && op.identifier.contentEquals("length")) "length"
                                else hold(t,"The shared dye palette array may not escape or be aliased")
                            else -> hold(t,"The shared dye palette array may not escape or be aliased")
                        }
                        val end=b(t)
                        if(a(t)<0 || end !in (a(t)+name.length+1)..text.length ||
                            text.substring(end-name.length,end)!=name)hold(t,"Cannot edit the exact dye palette field token")
                        sites+=Site(end,ln(t),role)
                    }
                    super.visitMemberSelect(t,u)
                }
            }.scan(unit,null)
            return sites
        }
    }
}
