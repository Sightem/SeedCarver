package com.example.cracker;

import com.seedfinding.latticg.math.component.BigFraction;
import com.seedfinding.latticg.math.component.BigMatrix;
import com.seedfinding.latticg.math.component.BigVector;
import com.seedfinding.latticg.math.lattice.LLL.LLL;
import com.seedfinding.latticg.math.lattice.LLL.Result;

import java.math.BigInteger;
import java.util.function.BooleanSupplier;
import java.util.function.LongPredicate;

public final class FastLcgSolver {
    private static final long LCG_MULT = LargeFeatureSeedInverter.A;
    private static final long LCG_ADD = LargeFeatureSeedInverter.C;
    private static final long MASK48 = LargeFeatureSeedInverter.MASK48;
    private static final BigInteger MODULUS = BigInteger.ONE.shiftLeft(48);

    public record Constraint(int step, long lo, long hi) {}

    private FastLcgSolver() {}

    // compose the lcg k times so s_k = mult * s_0 + add mod 2^48
    private static long[] lcgPower(final int steps) {
        long mult = 1L;
        long add = 0L;

        for (int i = 0; i < steps; i++) {
            mult = (mult * LCG_MULT) & MASK48;
            add = (add * LCG_MULT + LCG_ADD) & MASK48;
        }

        return new long[]{mult, add};
    }

    public static long solve(final Constraint[] constraints, final long maxNodes,
                             final BooleanSupplier cancelled, final LongPredicate onCandidate) {
        final int dim = constraints.length;
        final long[] stepMult = new long[dim];
        final long[] stepAdd = new long[dim];
        final double[] boxCenter = new double[dim];
        final double[] halfWidth = new double[dim];

        // shift each interval [lo hi] by step add so the lattice only tracks linear terms mult * s0 mod 2^48
        double maxHalfWidth = 0.0;
        for (int i = 0; i < dim; i++) {
            final long[] power = lcgPower(constraints[i].step());
            stepMult[i] = power[0];
            stepAdd[i] = power[1];

            boxCenter[i] = 0.5 * ((double) constraints[i].lo() + (double) constraints[i].hi()) - (double) stepAdd[i];
            halfWidth[i] = 0.5 * ((double) constraints[i].hi() - (double) constraints[i].lo()) + 1.0;

            if (halfWidth[i] > maxHalfWidth) {
                maxHalfWidth = halfWidth[i];
            }
        }

        // scale columns by max half width / half width so the constraint box becomes roughly cubic for lll
        final long[] weights = new long[dim];
        for (int i = 0; i < dim; i++) {
            weights[i] = Math.max(1L, Math.round(maxHalfWidth / halfWidth[i]));
        }

        // multiply by inv(step mult[0]) mod 2^48 so coordinate 0 directly represents v0 = sk0 - add0
        final long invMult0 = BigInteger.valueOf(stepMult[0]).modInverse(MODULUS).longValue() & MASK48;
        final long[] relMult = new long[dim];
        for (int i = 0; i < dim; i++) {
            relMult[i] = (stepMult[i] * invMult0) & MASK48;
        }

        // build weighted lattice basis with row 0 holding rel mult and rows 1 to dim holding 2^48 wraparound vectors
        final BigMatrix basis = new BigMatrix(dim, dim);
        for (int col = 0; col < dim; col++) {
            final BigInteger entry = BigInteger.valueOf(weights[col]).multiply(BigInteger.valueOf(relMult[col]));
            basis.set(0, col, new BigFraction(entry));
        }

        for (int row = 1; row < dim; row++) {
            final BigInteger entry = BigInteger.valueOf(weights[row]).multiply(MODULUS);
            basis.set(row, row, new BigFraction(entry));
        }

        // run exact rational lll reduction once then move to primitive arrays for fast enumeration
        final Result lllResult = LLL.reduce(basis);
        final BigMatrix reduced = lllResult.getReducedBasis();
        final BigMatrix gramSchmidt = lllResult.getGramSchmidtBasis();
        final BigVector gramSchmidtSizes = lllResult.getGramSchmidtSizes();

        final long[] unscaledCol0 = new long[dim];
        final double[][] reducedBasis = new double[dim][dim];
        final double[][] orthoBasis = new double[dim][dim];
        final double[] orthoNorms = new double[dim];

        for (int row = 0; row < dim; row++) {
            unscaledCol0[row] = reduced.get(row, 0).getNumerator()
                    .divide(BigInteger.valueOf(weights[0])).longValue();
            orthoNorms[row] = gramSchmidtSizes.get(row).toDouble();

            for (int col = 0; col < dim; col++) {
                reducedBasis[row][col] = reduced.get(row, col).toDouble();
                orthoBasis[row][col] = gramSchmidt.get(row, col).toDouble();
            }
        }

        // circumsphere squared radius around the scaled constraint box equals sum of scaled half width^2
        final double[] scaledTarget = new double[dim];
        final double[] scaledHalfWidth = new double[dim];
        double rawSphereRadiusSq = 0.0;

        for (int i = 0; i < dim; i++) {
            scaledTarget[i] = weights[i] * boxCenter[i];
            scaledHalfWidth[i] = weights[i] * halfWidth[i];
            rawSphereRadiusSq += scaledHalfWidth[i] * scaledHalfWidth[i];
        }
        final double sphereRadiusSq = rawSphereRadiusSq * (1.0 + 1e-7);

        // project target box and basis vectors onto gram schmidt axes
        // proj radii[j] bounds |<box offset bj*>| / ||bj*||^2 via holder inequality
        // mu[k][j] = <bk bj*> / ||bj*||^2 for k > j
        final double[] projRadii = new double[dim];
        final double[] targetProj = new double[dim];
        final double[][] gramSchmidtMu = new double[dim][dim];

        for (int j = 0; j < dim; j++) {
            double radiusSum = 0.0;
            double targetDot = 0.0;

            for (int i = 0; i < dim; i++) {
                radiusSum += scaledHalfWidth[i] * Math.abs(orthoBasis[j][i]);
                targetDot += scaledTarget[i] * orthoBasis[j][i];
            }

            projRadii[j] = radiusSum / orthoNorms[j];
            targetProj[j] = targetDot / orthoNorms[j];

            for (int k = j + 1; k < dim; k++) {
                double dot = 0.0;
                for (int i = 0; i < dim; i++) {
                    dot += reducedBasis[k][i] * orthoBasis[j][i];
                }
                gramSchmidtMu[k][j] = dot / orthoNorms[j];
            }
        }

        final long[] loBounds = new long[dim];
        final long[] hiBounds = new long[dim];
        for (int i = 0; i < dim; i++) {
            loBounds[i] = constraints[i].lo();
            hiBounds[i] = constraints[i].hi();
        }

        final DfsState state = new DfsState(
                dim, unscaledCol0, orthoNorms, projRadii, targetProj, gramSchmidtMu,
                stepMult, stepAdd, loBounds, hiBounds, invMult0, sphereRadiusSq,
                maxNodes, cancelled, onCandidate);

        state.dfs(dim - 1, sphereRadiusSq);
        return state.nodesVisited;
    }

    private static final class DfsState {
        final int dim;
        final long[] unscaledCol0;
        final long[] stepMult;
        final long[] stepAdd;
        final long[] loBounds;
        final long[] hiBounds;
        final double[] orthoNorms;
        final double[] projRadii;
        final double[] targetProj;
        final double[][] gramSchmidtMu;
        final long invMult0;
        final long maxNodes;
        final double sphereRadiusSq;
        final BooleanSupplier cancelled;
        final LongPredicate onCandidate;
        final long[] coords;
        long nodesVisited = 0;
        boolean stopped = false;

        DfsState(final int dim, final long[] unscaledCol0, final double[] orthoNorms, final double[] projRadii,
                 final double[] targetProj, final double[][] gramSchmidtMu, final long[] stepMult, final long[] stepAdd,
                 final long[] loBounds, final long[] hiBounds, final long invMult0, final double sphereRadiusSq,
                 final long maxNodes, final BooleanSupplier cancelled, final LongPredicate onCandidate) {
            this.dim = dim;
            this.unscaledCol0 = unscaledCol0;
            this.orthoNorms = orthoNorms;
            this.projRadii = projRadii;
            this.targetProj = targetProj;
            this.gramSchmidtMu = gramSchmidtMu;
            this.stepMult = stepMult;
            this.stepAdd = stepAdd;
            this.loBounds = loBounds;
            this.hiBounds = hiBounds;
            this.invMult0 = invMult0;
            this.sphereRadiusSq = sphereRadiusSq;
            this.maxNodes = maxNodes;
            this.cancelled = cancelled;
            this.onCandidate = onCandidate;
            this.coords = new long[dim];
        }

        void dfs(final int level, final double remainingRadiusSq) {
            if (stopped || ++nodesVisited > maxNodes) {
                return;
            }

            if ((nodesVisited & 4095L) == 0L && cancelled.getAsBoolean()) {
                stopped = true;
                return;
            }

            // compute conditional center cj = target proj[j] - sum_{k > j} coords[k] * mu[k][j]
            double center = targetProj[level];
            for (int k = level + 1; k < dim; k++) {
                center -= coords[k] * gramSchmidtMu[k][level];
            }

            // intersect the box projection interval with the remaining sphere bound sqrt(rem / ||bj*||^2)
            final double sphereBound = Math.sqrt(Math.max(0.0, remainingRadiusSq) / orthoNorms[level]);
            final double radius = Math.min(projRadii[level], sphereBound) + 1e-5;
            final long minCoord = (long) Math.ceil(center - radius);
            final long maxCoord = (long) Math.floor(center + radius);

            if (level == 0) {
                enumerateLeaf(minCoord, maxCoord);
                return;
            }

            final double normSq = orthoNorms[level];
            final double epsilon = -1e-6 * sphereRadiusSq;

            // schnorr euchner zigzag order starts at the nearest integer to center so closest points hit first
            final long nearest = Math.round(center);
            if (nearest >= minCoord && nearest <= maxCoord) {
                tryBranch(level, nearest, center, remainingRadiusSq, normSq, epsilon);
            }

            for (long offset = 1; !stopped && nodesVisited <= maxNodes; offset++) {
                boolean anyInRange = false;

                final long upper = nearest + offset;
                if (upper >= minCoord && upper <= maxCoord) {
                    anyInRange = true;
                    tryBranch(level, upper, center, remainingRadiusSq, normSq, epsilon);
                }

                final long lower = nearest - offset;
                if (!stopped && nodesVisited <= maxNodes && lower >= minCoord && lower <= maxCoord) {
                    anyInRange = true;
                    tryBranch(level, lower, center, remainingRadiusSq, normSq, epsilon);
                }

                if (!anyInRange) {
                    break;
                }
            }
        }

        private void enumerateLeaf(final long minCoord, final long maxCoord) {
            // recover unscaled coordinate 0 via v0 = sum_i coords[i] * unscaled col0[i]
            long baseV0 = 0L;
            for (int row = 1; row < dim; row++) {
                baseV0 += coords[row] * unscaledCol0[row];
            }

            final long col0Step = unscaledCol0[0];
            final long add0 = stepAdd[0];
            final long lo0 = loBounds[0];
            final long hi0 = hiBounds[0];

            for (long coord0 = minCoord; coord0 <= maxCoord; coord0++) {
                final long stateAtStep0 = (baseV0 + coord0 * col0Step + add0) & MASK48;
                if (stateAtStep0 < lo0 || stateAtStep0 > hi0) {
                    continue;
                }

                // invert step 0 to recover internal lcg seed s0 = (state0 - add0) * inv mult0 mod 2^48
                final long seed0 = ((stateAtStep0 - add0) * invMult0) & MASK48;
                boolean matchesAll = true;

                for (int i = 1; i < dim; i++) {
                    final long stateAtStep = (stepMult[i] * seed0 + stepAdd[i]) & MASK48;
                    if (stateAtStep < loBounds[i] || stateAtStep > hiBounds[i]) {
                        matchesAll = false;
                        break;
                    }
                }

                if (matchesAll && onCandidate.test(seed0)) {
                    stopped = true;
                    return;
                }
            }
        }

        private void tryBranch(final int level, final long coordVal, final double center,
                               final double remainingRadiusSq, final double normSq, final double epsilon) {
            // subtract squared orthogonal distance (coord - center)^2 * ||bj*||^2 from remaining radius
            final double delta = coordVal - center;
            final double nextRemaining = remainingRadiusSq - delta * delta * normSq;
            if (nextRemaining < epsilon) {
                return;
            }

            coords[level] = coordVal;
            dfs(level - 1, nextRemaining);
        }
    }
}
