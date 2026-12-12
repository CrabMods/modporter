package com.modporter.rules.legacy

import java.security.MessageDigest
import kotlin.math.sqrt

/** Exact adaptation of RF Windmills 0.7c's original one-group triangle OBJ. */
internal object Forge1710To189WindmillRenderer {
    const val originalSha = "9922e97371a59df78b7aa8950124e494dafad1c9b8afaf27d28ff39aebc21628"
    private const val migratedSha = "2c3e104ef66303c9baecedf6d3233d65d1f550ccd9085b524bb2b7ae9d339a90"
    const val modelSha = "c86ecf98eed52e340b4d2d26ee847e2566f58b3edf673516702714ae998a0c4c"
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Position, old Forge-adjusted UV and old geometric face normal. */
    fun vertices(bytes: ByteArray): List<List<Float>> {
        require(sha(bytes) == modelSha) { "Unexpected original RF rotor OBJ digest" }
        val points = mutableListOf<List<Float>>()
        val uvs = mutableListOf<List<Float>>()
        val normals = mutableListOf<List<Float>>()
        val faces = mutableListOf<List<List<Int>>>()
        fun coords(tokens: List<String>, count: Int): List<Float> {
            require(tokens.size == count + 1)
            return tokens.drop(1).map { it.toFloat().also { n -> require(n.isFinite()) } }
        }
        for (line in bytes.toString(Charsets.UTF_8).lineSequence()) {
            val row = line.substringBefore('#').trim()
            if (row.isEmpty()) continue
            val tokens = row.split(Regex("\\s+"))
            when (tokens[0]) {
                "v" -> points += coords(tokens, 3)
                "vt" -> uvs += coords(tokens, 2).let { listOf(it[0], 1f - it[1]) }
                "vn" -> normals += coords(tokens, 3)
                "f" -> {
                    require(tokens.size == 4)
                    faces += tokens.drop(1).map { corner ->
                        corner.split('/').map { it.toInt() - 1 }.also {
                            require(it.size == 3 && it[0] in points.indices && it[1] in uvs.indices && it[2] in normals.indices)
                        }
                    }
                }
                else -> require(row in setOf("mtllib RotorBlockModel.mtl", "o Plane", "s off", "usemtl None"))
            }
        }
        require(points.size == 52 && uvs.size == 36 && normals.size == 6 && faces.size == 96)
        return faces.flatMap { face ->
            val xyz = face.map { points[it[0]] }
            val uv = face.map { uvs[it[1]] }
            val a = List(3) { (xyz[1][it] - xyz[0][it]).toDouble() }
            val b = List(3) { (xyz[2][it] - xyz[0][it]).toDouble() }
            val cross = List(3) { a[(it + 1) % 3] * b[(it + 2) % 3] - a[(it + 2) % 3] * b[(it + 1) % 3] }
            val length = sqrt(cross.sumOf { it * it }).toFloat().toDouble()

            val normal = cross.map { if (length < 1.0e-4) 0f else (it / length).toFloat() }
            val mid = List(2) { (uv[0][it] + uv[1][it] + uv[2][it]) / 3f }
            xyz.indices.map { i ->
                xyz[i] + List(2) { j -> uv[i][j] + if (uv[i][j] > mid[j]) -0.0005f else 0.0005f } + normal
            }
        }
    }

    fun rewrite(original: String, obj: ByteArray): String {
        val inputSha = sha(original.toByteArray(Charsets.UTF_8))
        val verts = vertices(obj)
        if (inputSha == migratedSha) return original
        require(inputSha == originalSha) { "Unexpected RF rotor renderer digest" }
        return emit(original, verts).also {
            require(sha(it.toByteArray(Charsets.UTF_8)) == migratedSha) { "Unexpected generated RF rotor renderer digest" }
        }
    }

    private fun emit(original: String, rows: List<List<Float>>): String {
        val table = rows.joinToString(",\n") { row ->
            "        {" + row.joinToString(", ") { it.toString() + "f" } + "}"
        }
        val render = """
    private static final float[][] ROTOR_MESH = {
$table
    };

    private static void renderOriginalRotorMesh() {
        Tessellator tess = Tessellator.getInstance();
        WorldRenderer buffer = tess.getWorldRenderer();
        buffer.begin(GL11.GL_TRIANGLES, DefaultVertexFormats.POSITION_TEX_NORMAL);
        for (float[] v : ROTOR_MESH) {
            buffer.pos(v[0], v[1], v[2]).tex(v[3], v[4]).normal(v[5], v[6], v[7]).endVertex();
        }
        tess.draw();
    }
"""
        val block = original.indexOf("    private static String objectModelPath")
        require(block >= 0)
        val body = original.indexOf("    @Override", block)
        require(body > block)
        return (original.substring(0, block) + render + "\n" + original.substring(body))
            .replace("import net.minecraft.tileentity.TileEntity;", """
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.WorldRenderer;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
""".trim())
            .replace("import net.minecraftforge.client.model.AdvancedModelLoader;\n", "")
            .replace("import net.minecraftforge.client.model.IModelCustom;\n", "")
            .replace("extends TileEntitySpecialRenderer {", "extends TileEntitySpecialRenderer<TileEntityRotorBlock> {")
            .replace("renderTileEntityAt(TileEntity pEntity, double pX, double pY, double pZ, float pDt)",
                "renderTileEntityAt(TileEntityRotorBlock entity, double pX, double pY, double pZ, float pDt, int destroyStage)")
            .replace("        TileEntityRotorBlock entity = (TileEntityRotorBlock)pEntity;\n", "")
            .replace("        model.renderAll();", "        renderOriginalRotorMesh();")
    }
}
