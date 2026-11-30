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
import org.locationtech.jts.algorithm.LineIntersector;
import org.locationtech.jts.algorithm.RobustLineIntersector;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.index.hprtree.HPRtree;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Counts the pairs of edges of geometries that meet, and tells which edges run
 * along others.
 */
final class EdgeIndex {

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

        boolean isPoint() {
            return start.equals2D(end);
        }

        Edge inOrder() {
            return start.compareTo(end) <= 0 ? this : new Edge(end, start);
        }

        /**
         * @return the part of this edge that runs along the other one, in order, or
         * {@code null}
         */
        Edge along(Edge other, LineIntersector intersector) {
            intersector.computeIntersection(start, end, other.start, other.end);
            return intersector.getIntersectionNum() == LineIntersector.COLLINEAR_INTERSECTION
                    ? new Edge(intersector.getIntersection(0).copy(), intersector.getIntersection(1).copy()).inOrder()
                    : null;
        }
    }

    private final List<Edge> edges = new ArrayList<>();
    private final HPRtree    index = new HPRtree();

    private EdgeIndex() {
    }

    /**
     * @param geometries geometries
     * @return the edges of their lines and areas
     */
    static EdgeIndex of(Collection<Geometry> geometries) {
        val index = new EdgeIndex();
        for (val geometry : geometries) {
            for (val line : LinearComponentExtracter.getLines(geometry)) {
                val positions = ((LineString) line).getCoordinates();
                for (var i = 1; i < positions.length; i++) {
                    val edge = new Edge(positions[i - 1], positions[i]);
                    index.edges.add(edge);
                    index.index.insert(edge.bounds(), edge);
                }
            }
        }
        return index;
    }

    int size() {
        return edges.size();
    }

    /**
     * @return the number of pairs of edges whose bounding rectangles meet, or more
     * than the limit
     */
    long closePairs(long limit) {
        return (count(this, null, 2 * limit + size()) - size() + 1) / 2;
    }

    /**
     * @return the number of pairs of edges that share a point that is not an end of
     * both, or more than the limit
     */
    long crossings(long limit) {
        return (count(this, new RobustLineIntersector(), 2 * limit) + 1) / 2;
    }

    /**
     * @return the number of pairs of an edge and one of the other index whose
     * bounding rectangles meet, or more than the limit
     */
    long pairsWith(EdgeIndex other, long limit) {
        return size() > other.size() ? other.count(this, null, limit) : count(other, null, limit);
    }

    /**
     * @param other the edges of lines
     * @param work counts the steps
     * @return whether they run along these edges everywhere, which is not known if
     * the work is exceeded
     */
    boolean covers(EdgeIndex other, ComparisonWork work) {
        val intersector = new RobustLineIntersector();
        return other.edges.stream().allMatch(edge -> edge.isPoint() || covers(edge.inOrder(), intersector, work));
    }

    private boolean covers(Edge edge, LineIntersector intersector, ComparisonWork work) {
        val close = new ArrayList<Edge>();
        index.query(edge.bounds(), met -> close.add((Edge) met));
        if (!work.compareEdges(close.size())) {
            return false;
        }
        val along   = close.stream().map(met -> edge.along(met, intersector)).filter(Objects::nonNull)
                .sorted(Comparator.comparing(Edge::start)).toList();
        var reached = edge.start();
        for (val part : along) {
            if (part.start().compareTo(reached) > 0) {
                return false;
            }
            if (part.end().compareTo(reached) > 0) {
                reached = part.end();
            }
        }
        return reached.equals2D(edge.end());
    }

    /**
     * @param direction what a bounding rectangle covers in one direction
     * @return what each edge covers
     */
    List<Span> spans(Function<Envelope, Span> direction) {
        return edges.stream().map(edge -> direction.apply(edge.bounds())).toList();
    }

    private long count(EdgeIndex other, LineIntersector intersector, long limit) {
        if (other.edges.isEmpty()) {
            return 0;
        }
        val count = new long[1];
        for (val edge : edges) {
            other.index.query(edge.bounds(), met -> {
                if (intersector == null || edge.crosses((Edge) met, intersector)) {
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
