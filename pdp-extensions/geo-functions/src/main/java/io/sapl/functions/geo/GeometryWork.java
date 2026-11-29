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
import lombok.experimental.UtilityClass;
import lombok.val;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.util.LinearComponentExtracter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Counts what an overlay of geometries will cost before it starts.
 */
@UtilityClass
class GeometryWork {

    static final String ERROR_TOO_MANY_CLOSE_EDGES = "Geometry exceeds the maximum of %s pairs of close edges.";
    static final String ERROR_TOO_MANY_CROSSINGS   = "Geometries exceed the maximum of %s pairs of edges that cross.";
    static final String ERROR_TOO_MANY_OVERLAPS    = "Geometries exceed the maximum of %s pairs of a line and an edge that overlap from south to north.";

    static final int MAX_CLOSE_EDGES    = 1_000_000;
    static final int MAX_CROSSING_EDGES = 50_000;
    static final int MAX_OVERLAPS       = 50_000_000;

    private static final int CLOSE_EDGES_PER_CROSSING = 20;

    /**
     * @param geometries geometries that are overlaid
     * @param maxCrossings the most pairs of edges that cross or overlap
     * @return an error if their edges meet or cross too often, else {@code null}
     */
    static Value problemOfOverlay(Collection<Geometry> geometries, int maxCrossings) {
        val edges = EdgeIndex.of(geometries);
        if ((long) edges.size() * edges.size() <= maxCrossings) {
            return null;
        }
        if (Span.overlaps(ringsOf(geometries), edges.spans(Span::fromSouthToNorth)) > MAX_OVERLAPS) {
            return Value.error(ERROR_TOO_MANY_OVERLAPS, MAX_OVERLAPS);
        }
        val maxCloseEdges = maxCrossings * CLOSE_EDGES_PER_CROSSING;
        if (edges.closePairs(maxCloseEdges) > maxCloseEdges) {
            return Value.error(ERROR_TOO_MANY_CLOSE_EDGES, maxCloseEdges);
        }
        if (edges.crossings(maxCrossings) > maxCrossings) {
            return Value.error(ERROR_TOO_MANY_CROSSINGS, maxCrossings);
        }
        return null;
    }

    private static List<Span> ringsOf(Collection<Geometry> geometries) {
        val rings = new ArrayList<Span>();
        for (val geometry : geometries) {
            for (val ring : LinearComponentExtracter.getLines(geometry)) {
                rings.add(Span.fromSouthToNorth(((LineString) ring).getEnvelopeInternal()));
            }
        }
        return rings;
    }
}
