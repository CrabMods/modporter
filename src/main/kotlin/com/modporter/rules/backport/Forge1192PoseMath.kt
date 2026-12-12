package com.modporter.rules.backport

/**
 * Inline private adapter for the stock 1.20.1 pose convention. Rotation is
 * post-multiplication in column-major order. Keep the parenthesization:
 * both translation and the legacy quaternion path round differently.
 * Baseline: stock non-FMA JOML 1.10.5. Not a general JOML type adapter.
 */
internal object Forge1192PoseMath {
    val source = """
        private static final class ModPortPose {
            private static final int XN = 0, XP = 1, YN = 2, YP = 3, ZN = 4, ZP = 5;
            private static final int DEGREES = 0, RADIANS = 1;

            // Recover cosine with the quadrant and float rounding used by the source.
            private void rotate(PoseStack stack, int axis, int unit, float value) {
                float radians = unit == 0 ? value * 0.017453292F : value;
                float half = ((axis & 1) == 0 ? -radians : radians) * 0.5F;
                float sin = (float)java.lang.Math.sin(half);
                float cos = (float)java.lang.Math.sqrt(1.0F - sin * sin);
                float phase = half + 1.5707964F;
                phase -= (int)(phase / 6.2831855F) * 6.2831855F;
                if (phase < 0.0F) phase += 6.2831855F;
                if (phase >= 3.1415927F) cos = -cos;
                float x = axis < 2 ? sin : 0.0F;
                float y = axis >= 2 && axis < 4 ? sin : 0.0F;
                float z = axis >= 4 ? sin : 0.0F;
                float xx = x * x, yy = y * y, zz = z * z, cc = cos * cos;
                float xy = (x * y) * 2.0F, xz = (x * z) * 2.0F, yz = (y * z) * 2.0F;
                float xc = (x * cos) * 2.0F, yc = (y * cos) * 2.0F, zc = (z * cos) * 2.0F;
                float m00 = cc + xx - zz - yy, m10 = xy + zc, m20 = xz - yc;
                float m01 = -zc + xy, m11 = yy - zz + cc - xx, m21 = yz + xc;
                float m02 = xz + yc, m12 = yz - xc, m22 = zz - yy - xx + cc;
                var frame = stack.last();
                buffer.clear();
                float[] a = buffer.array();
                frame.pose().store(buffer);
                classify(a);
                if (translation) {
                    a[0] = m00; a[1] = m10; a[2] = m20;
                    a[4] = m01; a[5] = m11; a[6] = m21;
                    a[8] = m02; a[9] = m12; a[10] = m22;
                } else {
                    for (int i = 0; i < (affine ? 3 : 4); i++) {
                        float u = a[i], v = a[i+4], w = a[i+8];
                        a[i] = u * m00 + v * m10 + w * m20;
                        a[i+4] = u * m01 + v * m11 + w * m21;
                        a[i+8] = u * m02 + v * m12 + w * m22;
                    }
                }
                if (affine) a[3] = a[7] = a[11] = 0.0F;
                identity = translation = false;
                frame.pose().load(buffer);
                m01 = xy - zc;
                frame.normal().store(buffer);
                for (int i = 0; i < 3; i++) {
                    float u = a[i], v = a[i+3], w = a[i+6];
                    a[i] = u * m00 + v * m10 + w * m20;
                    a[i+3] = u * m01 + v * m11 + w * m21;
                    a[i+6] = u * m02 + v * m12 + w * m22;
                }
                frame.normal().load(buffer);
            }

            private final java.nio.FloatBuffer buffer = java.nio.FloatBuffer.allocate(16);
            private boolean initialized, affine, translation, identity;

            // A zero-angle rotation can leave numerical identity without the
            // identity shortcut. Classify the incoming frame once, not after each edit.
            private void classify(float[] a) {
                if (initialized) return;
                affine = a[3] == 0 && a[7] == 0 && a[11] == 0 && a[15] == 1;
                translation = affine && a[0] == 1 && a[5] == 1 && a[10] == 1 &&
                        a[1] == 0 && a[2] == 0 && a[4] == 0 && a[6] == 0 && a[8] == 0 && a[9] == 0;
                identity = translation && a[12] == 0 && a[13] == 0 && a[14] == 0;
                initialized = true;
            }

            private void translate(PoseStack stack, double dx, double dy, double dz) {
                var matrix = stack.last().pose();
                buffer.clear();
                matrix.store(buffer);
                float[] m = buffer.array();
                float x = (float)dx, y = (float)dy, z = (float)dz;
                classify(m);
                if (identity) {
                    m[12] = x; m[13] = y; m[14] = z;
                } else {
                    for (int i = 0; i < 4; i++) {
                        m[12 + i] = m[i] * x + (m[4 + i] * y + (m[8 + i] * z + m[12 + i]));
                    }
                }
                identity = false;
                matrix.load(buffer);
            }

            private void scale(PoseStack stack, float x, float y, float z) {
                var frame = stack.last();
                buffer.clear();
                float[] m = buffer.array();
                frame.pose().store(buffer);
                classify(m);
                if (identity) {
                    m[0] = x; m[5] = y; m[10] = z;
                } else {
                    for (int i = 0; i < 4; i++) {
                        m[i] *= x; m[i+4] *= y; m[i+8] *= z;
                    }
                }
                identity = translation = false;
                frame.pose().load(buffer);
                boolean uniform = x == y && y == z;
                if (uniform && x > 0) return;
                frame.normal().store(buffer);
                if (uniform) for (int i = 0; i < 9; i++) m[i] = -m[i];
                float rx = 1.0F / x, ry = 1.0F / y, rz = 1.0F / z;
                float k = net.minecraft.util.Mth.fastInvCubeRoot(rx * ry * rz);
                for (int i = 0; i < 3; i++) {
                    m[i] *= k * rx; m[i+3] *= k * ry; m[i+6] *= k * rz;
                }
                frame.normal().load(buffer);
            }
        }
    """.trimIndent()
}
