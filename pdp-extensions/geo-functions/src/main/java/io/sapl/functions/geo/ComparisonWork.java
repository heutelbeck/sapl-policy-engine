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
package io.sapl.functions.geo;

import io.sapl.api.model.Value;
import lombok.val;

/**
 * Counts the steps of a comparison of geometries. A comparison that takes too
 * many has no result.
 */
final class ComparisonWork {

    static final String ERROR_TOO_MANY_STEPS = "Geometry comparison exceeds the maximum of %s steps.";

    static final long MAX_COMPARISON_STEPS = 200_000_000L;

    // A step locates a point with respect to one position.
    static final int STEPS_OF_EDGES = 200;

    // Many lines that end at one position take longer than their pairs of edges.
    private static final int PAIRS_OF_LINES = 2;

    private long steps;

    /**
     * @param part a geometry
     * @param other another geometry
     * @return whether they may be compared
     */
    boolean compare(GeometryPart part, GeometryPart other) {
        val positions = (long) part.positions() + other.positions();
        if (other.isPoint()) {
            return locate(positions);
        }
        if (part.isPuntal() || other.isPuntal()) {
            return locate((long) part.positions() * other.positions());
        }
        val pairs = part.edges().pairsWith(other.edges(), remainingPairs());
        if (pairs == 0 && part.isArea()) {
            return locate((long) part.positions() * other.rings() + (long) part.rings() * other.positions());
        }
        if (part.isArea() && !locate(overlapsOfEdges(part, other))) {
            return false;
        }
        val allPairs = part.closeEdges() + other.closeEdges() + pairs;
        return compareEdges(positions + (part.isArea() ? allPairs : PAIRS_OF_LINES * allPairs));
    }

    private static long overlapsOfEdges(GeometryPart part, GeometryPart other) {
        val spans      = part.edges().spans(Span::fromWestToEast);
        val otherSpans = other.edges().spans(Span::fromWestToEast);
        return Span.overlaps(spans, spans) / 2 + Span.overlaps(otherSpans, otherSpans) / 2
                + Span.overlaps(spans, otherSpans);
    }

    /**
     * @param number the number of positions that are visited, or of pairs of edges
     * that are compared
     * @return whether the comparison may go on
     */
    boolean compareEdges(long number) {
        return locate(number * STEPS_OF_EDGES);
    }

    /**
     * @param positions the number of positions with respect to which a point is
     * located
     * @return whether the comparison may go on
     */
    boolean locate(long positions) {
        steps += positions;
        return !isExceeded();
    }

    private boolean isExceeded() {
        return steps > MAX_COMPARISON_STEPS;
    }

    /**
     * @param result the result
     * @return the result, or an error if it took too many steps
     */
    Value resultOf(boolean result) {
        return isExceeded() ? Value.error(ERROR_TOO_MANY_STEPS, MAX_COMPARISON_STEPS) : Value.of(result);
    }

    /**
     * @return the most pairs of edges that can still be compared
     */
    long remainingPairs() {
        return Math.max(0, MAX_COMPARISON_STEPS - steps) / STEPS_OF_EDGES;
    }
}
