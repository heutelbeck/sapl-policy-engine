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

import lombok.val;
import org.locationtech.jts.geom.Envelope;

import java.util.List;

/**
 * What a geometry covers in one direction.
 */
record Span(double start, double end) {

    static Span fromWestToEast(Envelope bounds) {
        return new Span(bounds.getMinX(), bounds.getMaxX());
    }

    static Span fromSouthToNorth(Envelope bounds) {
        return new Span(bounds.getMinY(), bounds.getMaxY());
    }

    /**
     * @param spans spans
     * @param others other ones
     * @return the number of pairs that overlap
     */
    static long overlaps(List<Span> spans, List<Span> others) {
        val starts = others.stream().mapToDouble(Span::start).sorted().toArray();
        val ends   = others.stream().mapToDouble(Span::end).sorted().toArray();
        return spans.stream()
                .mapToLong(span -> (long) countBelow(Math.nextUp(span.end()), starts) - countBelow(span.start(), ends))
                .sum();
    }

    private static int countBelow(double limit, double[] sorted) {
        var low  = 0;
        var high = sorted.length;
        while (low < high) {
            val middle = (low + high) >>> 1;
            if (sorted[middle] < limit) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }
}
