package com.modporter.compat.forge1122.noise;

import java.util.Random;

/** The old 2-D simplex sampling lattice, with the original nonpositive floor and RNG stream. */
public final class LegacySimplex2D {
    private static final double ROOT = Math.sqrt(3.0);
    private static final double SKEW = 0.5 * (ROOT - 1.0);
    private static final double UNSKEW = (3.0 - ROOT) / 6.0;
    private static final int[] GRADIENT_X = {1, -1, 1, -1, 1, -1, 1, -1, 0, 0, 0, 0};
    private static final int[] GRADIENT_Y = {1, 1, -1, -1, 0, 0, 0, 0, 1, -1, 1, -1};
    private final int[] permutation = new int[512];
    private final double xo, yo, zo;

    public LegacySimplex2D(Random random) {
        xo = random.nextDouble() * 256.0;
        yo = random.nextDouble() * 256.0;
        zo = random.nextDouble() * 256.0;
        for (int i = 0; i < 256; ++i) permutation[i] = i;
        for (int i = 0; i < 256; ++i) {
            int chosen = random.nextInt(256 - i) + i;
            int previous = permutation[i];
            permutation[i] = permutation[chosen];
            permutation[chosen] = previous;
            permutation[i + 256] = permutation[i];
        }
    }

    private static int oldFloor(double value) {
        return value > 0.0 ? (int) value : (int) value - 1;
    }

    private static double contribution(int gradient, double x, double y) {
        double attenuation = 0.5 - x * x - y * y;
        if (attenuation < 0.0) return 0.0;
        double squared = attenuation * attenuation;
        return squared * squared * (GRADIENT_X[gradient] * x + GRADIENT_Y[gradient] * y);
    }

    public double getValue(double x, double y) {
        double shift = (x + y) * SKEW;
        int cellX = oldFloor(x + shift), cellY = oldFloor(y + shift);
        double unshift = (cellX + cellY) * UNSKEW;
        double dx = x - (cellX - unshift), dy = y - (cellY - unshift);
        int stepX = dx > dy ? 1 : 0, stepY = 1 - stepX;
        double middleX = dx - stepX + UNSKEW, middleY = dy - stepY + UNSKEW;
        double farX = dx - 1.0 + 2.0 * UNSKEW, farY = dy - 1.0 + 2.0 * UNSKEW;
        int a = cellX & 255, b = cellY & 255;
        int g0 = permutation[a + permutation[b]] % 12;
        int g1 = permutation[a + stepX + permutation[b + stepY]] % 12;
        int g2 = permutation[a + 1 + permutation[b + 1]] % 12;
        return 70.0 * (contribution(g0, dx, dy) + contribution(g1, middleX, middleY) +
            contribution(g2, farX, farY));
    }
}
