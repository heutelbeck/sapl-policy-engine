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
import lombok.RequiredArgsConstructor;
import lombok.experimental.UtilityClass;
import lombok.val;
import org.locationtech.jts.algorithm.LineIntersector;
import org.locationtech.jts.algorithm.RobustLineIntersector;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.geom.util.PolygonExtracter;
import org.locationtech.jts.index.hprtree.HPRtree;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Counts what a computation on geometries will cost before it starts.
 * Computations compare edges whose bounding rectangles meet and locate
 * positions in areas.
 */
@UtilityClass
class GeometryWork {

    static final String ERROR_TOO_MANY_CLOSE_EDGES = "Geometry exceeds the maximum of %d pairs of close edges.";
    static final String ERROR_TOO_MANY_COMPARISONS = "Geometry collection comparison exceeds the maximum of %d pairwise checks.";
    static final String ERROR_TOO_MANY_CROSSINGS   = "Geometries exceed the maximum of %d pairs of edges that cross.";
    static final String ERROR_TOO_MANY_STEPS       = "Geometry comparison exceeds the maximum of %d steps.";

    static final int  MAX_CLOSE_EDGES          = 1_000_000;
    static final long MAX_COMPARISON_STEPS     = 200_000_000L;
    static final int  MAX_CROSSING_EDGES       = 50_000;
    static final long MAX_PAIRWISE_COMPARISONS = 1_000_000L;

    private static final int CLOSE_EDGES_PER_CROSSING = 20;
    private static final int NOT_COUNTED              = -1;

    // Locating a point takes a step for each position of the area.
    private static final long STEPS_OF_COMPARISON = 100;

    private record Edge(Coordinate start, Coordinate end) {

        Envelope bounds() {
            return new Envelope(start, end);
        }

        /**
         * @return whether the edges share a point that is not an end of both
         */
        boolean crosses(Edge other, LineIntersector intersector) {
            intersector.computeIntersection(start, end, other.start, other.end);
            return intersector.isInteriorIntersection();
        }
    }

    @RequiredArgsConstructor
    private static final class Part {

        private final Geometry geometry;
        private final long     positions;
        private final long     components;

        private long closeEdges = NOT_COUNTED;

        static Part of(Geometry geometry) {
            return new Part(geometry, geometry.getNumPoints(), componentsOf(geometry));
        }

        long closeEdges() {
            if (closeEdges == NOT_COUNTED) {
                closeEdges = pairsOf(edgesOf(geometry));
            }
            return closeEdges;
        }

        boolean isCloseTo(Part other) {
            return geometry.getEnvelopeInternal().intersects(other.geometry.getEnvelopeInternal());
        }

        long stepsOfComparison(Part other) {
            val located = components * other.positions + other.components * positions;
            if (isLocatedOnly(geometry, other.geometry) || isLocatedOnly(other.geometry, geometry)) {
                return located;
            }
            if (closeEdges() > MAX_CLOSE_EDGES || other.closeEdges() > MAX_CLOSE_EDGES) {
                return MAX_COMPARISON_STEPS + 1;
            }
            return (positions + closeEdges() + other.positions + other.closeEdges()) * STEPS_OF_COMPARISON + located;
        }

        private static boolean isLocatedOnly(Geometry geometry, Geometry other) {
            return geometry instanceof Point && (other instanceof Point || other instanceof Polygonal);
        }

        private static long componentsOf(Geometry geometry) {
            if (geometry instanceof Polygonal) {
                return PolygonExtracter.getPolygons(geometry).stream()
                        .mapToLong(polygon -> 1L + ((Polygon) polygon).getNumInteriorRing()).sum();
            }
            return geometry.getNumGeometries();
        }
    }

    /**
     * @param geometries geometries of which each is compared with each other one
     * @param others the other ones
     * @return an error if that takes too long, else {@code null}. Only geometries
     * whose bounding rectangles meet count.
     */
    static Value problemOfComparison(List<Geometry> geometries, List<Geometry> others) {
        if ((long) geometries.size() * others.size() > MAX_PAIRWISE_COMPARISONS) {
            return Value.error(ERROR_TOO_MANY_COMPARISONS.formatted(MAX_PAIRWISE_COMPARISONS));
        }
        val parts      = geometries.stream().map(Part::of).toList();
        val otherParts = others.stream().map(Part::of).toList();
        if (parts.size() == 1 && otherParts.size() == 1 && isSmall(parts.getFirst(), otherParts.getFirst())) {
            return null;
        }
        var steps = 0L;
        for (val part : parts) {
            for (val other : otherParts) {
                steps += part.isCloseTo(other) ? part.stepsOfComparison(other) : 0;
            }
            if (steps > MAX_COMPARISON_STEPS) {
                return hasTooManyCloseEdges(parts) || hasTooManyCloseEdges(otherParts) ? tooManyCloseEdges()
                        : tooManySteps();
            }
        }
        steps += pairsOf(edgesOf(geometries), edgesOf(others)) * STEPS_OF_COMPARISON;
        return steps > MAX_COMPARISON_STEPS ? tooManySteps() : null;
    }

    private static boolean isSmall(Part part, Part other) {
        val positions = part.positions + other.positions;
        return positions * positions * STEPS_OF_COMPARISON <= MAX_COMPARISON_STEPS;
    }

    private static boolean hasTooManyCloseEdges(List<Part> parts) {
        return parts.stream().anyMatch(part -> part.closeEdges > MAX_CLOSE_EDGES);
    }

    /**
     * @param geometries geometries that are overlaid
     * @param maxCrossings the most pairs of edges that cross or overlap
     * @return an error if their edges meet or cross too often, else {@code null}
     */
    static Value problemOfOverlay(Collection<Geometry> geometries, int maxCrossings) {
        val edges = edgesOf(geometries);
        if ((long) edges.size() * edges.size() <= maxCrossings) {
            return null;
        }
        val maxCloseEdges = maxCrossings * CLOSE_EDGES_PER_CROSSING;
        if (pairsOf(edges) > maxCloseEdges) {
            return Value.error(ERROR_TOO_MANY_CLOSE_EDGES.formatted(maxCloseEdges));
        }
        if (count(edges, edges, new RobustLineIntersector(), 2L * maxCrossings) > 2L * maxCrossings) {
            return Value.error(ERROR_TOO_MANY_CROSSINGS.formatted(maxCrossings));
        }
        return null;
    }

    private static Value tooManyCloseEdges() {
        return Value.error(ERROR_TOO_MANY_CLOSE_EDGES.formatted(MAX_CLOSE_EDGES));
    }

    private static Value tooManySteps() {
        return Value.error(ERROR_TOO_MANY_STEPS.formatted(MAX_COMPARISON_STEPS));
    }

    private static List<Edge> edgesOf(Collection<Geometry> geometries) {
        return geometries.stream().flatMap(geometry -> edgesOf(geometry).stream()).toList();
    }

    private static List<Edge> edgesOf(Geometry geometry) {
        val edges = new ArrayList<Edge>();
        for (val line : LinearComponentExtracter.getLines(geometry)) {
            val positions = ((LineString) line).getCoordinates();
            for (var i = 1; i < positions.length; i++) {
                edges.add(new Edge(positions[i - 1], positions[i]));
            }
        }
        return edges;
    }

    /**
     * @return the number of pairs of edges whose bounding rectangles meet, or more
     * than the limit
     */
    private static long pairsOf(List<Edge> edges) {
        return (count(edges, edges, null, 2L * MAX_CLOSE_EDGES + edges.size()) - edges.size() + 1) / 2;
    }

    private static long pairsOf(List<Edge> edges, List<Edge> others) {
        return count(edges, others, null, MAX_COMPARISON_STEPS / STEPS_OF_COMPARISON);
    }

    /**
     * @return the number of ordered pairs of edges whose bounding rectangles meet
     * and that cross if an intersector is given, or more than the limit
     */
    private static long count(List<Edge> edges, List<Edge> others, LineIntersector intersector, long limit) {
        if (edges.isEmpty() || others.isEmpty()) {
            return 0;
        }
        val index = new HPRtree();
        for (val other : others) {
            index.insert(other.bounds(), other);
        }
        val count = new long[1];
        for (val edge : edges) {
            index.query(edge.bounds(), other -> {
                if (intersector == null || edge.crosses((Edge) other, intersector)) {
                    count[0]++;
                }
            });
            if (count[0] > limit) {
                break;
            }
        }
        return count[0];
    }
}
