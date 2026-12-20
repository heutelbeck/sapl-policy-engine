/*
 * Copyright (C) 2017-2026 Dominic Heutelbeck (dominic@heutelbeck.com)
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.sapl.node.cli.benchmark;

import java.io.PrintWriter;
import java.util.function.IntToLongFunction;

import org.jspecify.annotations.Nullable;

import lombok.experimental.UtilityClass;
import lombok.val;

/** Warmup traffic is discarded before either transport starts measuring. */
@UtilityClass
class LoadtestWarmup {

    private static final int CONVERGENCE_THRESHOLD = 5;
    private static final int CONVERGENCE_WINDOW    = 3;
    private static final int MAX_WARMUP_ITERATIONS = 15;
    private static final int WARMUP_INTERVAL_SECS  = 3;

    static void run(@Nullable Integer seconds, PrintWriter out, IntToLongFunction runInterval) {
        if (seconds != null) {
            if (seconds > 0) {
                val operations = runInterval.applyAsLong(seconds);
                out.printf("  Warmup: %d s, %d/s%n", seconds, operations / seconds);
                out.flush();
            }
            return;
        }

        out.print("  Warmup: ");
        val samples = new long[MAX_WARMUP_ITERATIONS];
        for (int i = 0; i < MAX_WARMUP_ITERATIONS; i++) {
            samples[i] = runInterval.applyAsLong(WARMUP_INTERVAL_SECS) / WARMUP_INTERVAL_SECS;
            out.printf("%d/s ", samples[i]);
            out.flush();
            if (isConverged(samples, i)) {
                out.println("(converged)");
                return;
            }
        }
        out.println("(max iterations)");
    }

    private static boolean isConverged(long[] samples, int currentIndex) {
        if (currentIndex < CONVERGENCE_WINDOW - 1) {
            return false;
        }
        val current = samples[currentIndex];
        for (int j = 1; j < CONVERGENCE_WINDOW; j++) {
            val prev = samples[currentIndex - j];
            if (prev > 0 && Math.abs(current - prev) * 100 / prev > CONVERGENCE_THRESHOLD) {
                return false;
            }
        }
        return true;
    }

}
