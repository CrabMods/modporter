package com.modporter.rules.forge1165to1182

/** A source-independent IR of ordered vanilla cuboids. Only literal CPU construction belongs here. */
internal object Forge1165OwnedModelGraph {
    private val javaIdentifier=Regex("[A-Za-z_][A-Za-z0-9_]*")
    private val decimal=Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?[fF]?")
    internal data class Cube(val u:Int,val v:Int,val xyz:List<String>,val size:List<String>,val inflate:String,val mirror:Boolean)
    internal data class Node(val name:String,val width:Int,val height:Int,val pose:List<String>,val cubes:List<Cube>,val children:List<String>,val rotation:List<String>?=null)
    internal data class Output(val code:String,val generatedNames:Set<String>)
    private fun number(s:String):Float? = if(decimal.matches(s)) s.removeSuffix("F").removeSuffix("f").toFloatOrNull()
        ?.takeIf { it.isFinite() && it in -4096f..4096f } else null

    fun emit(nodes:List<Node>,reservedNames:Set<String>):Output? {
        if(nodes.size !in 1..64 || nodes.sumOf { it.cubes.size } > 256)return null
        val byName=nodes.associateBy { it.name }
        if(byName.size!=nodes.size || nodes.any { !javaIdentifier.matches(it.name) })return null
        val parents=mutableMapOf<String,String>()
        if(nodes.any { n->n.children.any { it !in byName || parents.put(it,n.name)!=null } })return null
        val parts=mutableListOf<Node>()
        val visited=mutableSetOf<String>()
        val active=mutableSetOf<String>()
        fun visit(n:Node,depth:Int):Boolean {
            if(depth>16 || !active.add(n.name))return false
            if(!visited.add(n.name) || n.children.any { !visit(byName.getValue(it),depth+1) })return false
            active.remove(n.name);parts.add(n);return true
        }
        if(nodes.filter { it.name !in parents }.any { !visit(it,0) } || parts.size!=nodes.size)return null
        if(nodes.any { n->
            n.width !in 1..4096 || n.height !in 1..4096 || n.pose.size!=3 || n.pose.any { number(it)==null } ||
                n.rotation?.let { it.size!=3 || it.any { s->number(s)?.let { t->t in -16f..16f }!=true } }==true || n.cubes.isEmpty() || n.cubes.any { c->
                    c.u !in 0..4096 || c.v !in 0..4096 || c.xyz.size!=3 || c.size.size!=3 ||
                        c.xyz.any { number(it)==null } ||
                        c.size.any { val z=number(it); z==null || z<0 || z>1024 } ||
                        number(c.inflate)?.let { it<0 || it>2 }!=false
                }
        })return null
        val generated=linkedSetOf<String>()
        fun take():String {
            var i=generated.size
            while(true) {
                val name="__modporterModel"+i++
                if(name !in reservedNames && name !in byName && generated.add(name))return name
            }
        }
        val part="net.minecraft.client.model.geom.ModelPart"
        val layer="net.minecraft.client.model.geom.builders."
        val poseType="net.minecraft.client.model.geom.PartPose"
        val out=StringBuilder()
        fun floatArg(s:String) = if(s.endsWith('f',true))s else "((float)($s))"
        for(n in parts) {
            val builder=take();val cubes=take();val childMap=take();val cube=take()
            out.append("final ").append(layer).append("CubeListBuilder ").append(builder).append(" = ").append(layer).append("CubeListBuilder.create();\n")
            for(c in n.cubes) {
                out.append(builder).append(".texOffs(").append(c.u).append(", ").append(c.v).append(").mirror(").append(c.mirror)
                    .append(").addBox(").append((c.xyz+c.size).joinToString(", ",transform=::floatArg))
                    .append(", new ").append(layer).append("CubeDeformation(").append(floatArg(c.inflate)).append("));\n")
            }
            out.append("final java.util.List<").append(part).append(".Cube> ").append(cubes).append(" = new java.util.ArrayList<>();\n")
            out.append("for (").append(layer).append("CubeDefinition ").append(cube).append(" : ").append(builder).append(".getCubes()) ")
                .append(cubes).append(".add(").append(cube).append(".bake(").append(n.width).append(", ").append(n.height).append("));\n")
            out.append("final java.util.Map<java.lang.String, ").append(part).append("> ").append(childMap).append(" = new java.util.LinkedHashMap<>();\n")
            for(c in n.children)out.append(childMap).append(".put(\"").append(c).append("\", ").append(c).append(");\n")
            out.append("final ").append(part).append(' ').append(n.name).append(" = new ").append(part)
                .append("(java.util.List.copyOf(").append(cubes).append("), java.util.Collections.unmodifiableMap(").append(childMap).append("));\n")
            out.append(n.name).append(".loadPose(").append(poseType)
                .append(if(n.rotation==null)".offset(" else ".offsetAndRotation(")
                .append((n.pose+(n.rotation?:emptyList())).joinToString(", ",transform=::floatArg)).append("));\n")
        }
        return Output(out.toString(),generated)
    }
}
