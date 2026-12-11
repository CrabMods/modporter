package com.modporter.compat.forge1192.renderquads;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import com.mojang.math.Transformation;
import com.mojang.math.Vector3f;
import com.mojang.math.Vector4f;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraftforge.client.model.IQuadTransformer;

/** CPU-only legacy BLOCK-format quad copies. Not the modern in-place normal encoder. */
public final class LegacyBlockQuadCopies {
    private final Transformation transformation;

    public LegacyBlockQuadCopies(Transformation transformation) {
        this.transformation = transformation;
    }

    public List<BakedQuad> processMany(List<BakedQuad> input) {
        if (input.size() == 0) return Collections.emptyList();
        List<BakedQuad> result = new ArrayList<>();
        for (BakedQuad quad : input) {
            int[] inputWords = quad.getVertices();
            int[] outputWords = inputWords.clone();
            transformBlockWords(inputWords, outputWords);
            result.add(new BakedQuad(outputWords, quad.getTintIndex(), quad.getDirection(), quad.getSprite(), quad.isShade()));
        }
        return result;
    }

    private void transformBlockWords(int[] source, int[] destination) {
        int stride = DefaultVertexFormat.BLOCK.getVertexSize();
        int positionOffset = IQuadTransformer.POSITION;
        int normalOffset = IQuadTransformer.NORMAL;
        if (stride != 32 || positionOffset != 0 || normalOffset != 7)
            throw new IllegalStateException("Unexpected Forge BLOCK vertex format");
        int vertices = source.length * Integer.BYTES / stride;
        int wordsPerVertex = stride / Integer.BYTES;
        for (int i = 0; i < vertices; ++i) {
            int p = wordsPerVertex * i;
            Vector4f v = new Vector4f(Float.intBitsToFloat(source[p]), Float.intBitsToFloat(source[p+1]),
                    Float.intBitsToFloat(source[p+2]), 1.0f);
            transformation.transformPosition(v);
            v.perspectiveDivide();
            destination[p] = Float.floatToRawIntBits(v.x());
            destination[p+1] = Float.floatToRawIntBits(v.y());
            destination[p+2] = Float.floatToRawIntBits(v.z());
        }
        for (int i = 0; i < vertices; ++i) {
            int n = wordsPerVertex * i + normalOffset;
            int word = source[n];
            if (word != 0) {
                Vector3f v = new Vector3f((byte)(word >>> 24) / 127f, (byte)(word >>> 16) / 127f,
                        (byte)(word >>> 8) / 127f);
                // Old Forge evaluates the transform (including exceptional values), but the
                // serialized normal uses the original normalized components divided again.
                transformation.transformNormal(v);
                v.normalize();
                destination[n] = word & 255;
            }
        }
    }
}
