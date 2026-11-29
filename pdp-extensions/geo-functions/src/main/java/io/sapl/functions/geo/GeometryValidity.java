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
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.CoordinateArrays;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Polygonal;
import org.locationtech.jts.geom.util.LinearComponentExtracter;
import org.locationtech.jts.index.hprtree.HPRtree;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Checks whether geometries are valid. The check of areas compares edges and
 * rings whose bounding rectangles meet, which has a limit.
 */
@UtilityClass
class GeometryValidity {

    static final String ERROR_INVALID_GEOMETRY         = "The geometry is not valid.";
    static final String ERROR_TOO_MANY_EDGES_THAT_MEET = "Geometry exceeds the maximum of %d pairs of close edges that can be validated.";
    static final String ERROR_TOO_MANY_RINGS_THAT_MEET = "Geometry exceeds the maximum of %d positions in pairs of close rings that can be validated.";

    static final int MAX_CLOSE_EDGES          = 1_000_000;
    static final int MAX_CLOSE_RING_POSITIONS = 100_000_000;

    /**
     * @param geometry a geometry
     * @return an error if the geometry is not valid or cannot be checked, else
     * {@code null}
     */
    static Value problemOf(Geometry geometry) {
        val parts   = GeometryRelations.partsOf(geometry);
        val problem = workProblem(parts);
        if (problem != null) {
            return problem;
        }
        return parts.stream().allMatch(Geometry::isValid) ? null : Value.error(ERROR_INVALID_GEOMETRY);
    }

    /**
     * @param geometry a geometry
     * @return whether it is valid, or an error if that cannot be checked
     */
    static Value isValid(Geometry geometry) {
        val problem = workProblem(GeometryRelations.partsOf(geometry));
        return problem == null ? Value.of(geometry.isValid()) : problem;
    }

    private static Value workProblem(List<Geometry> parts) {
        var edges     = 0L;
        var positions = 0L;
        for (val area : parts.stream().filter(Polygonal.class::isInstance).toList()) {
            val rings = ringsOf(area);
            edges     += meetingEdges(rings, 2L * MAX_CLOSE_EDGES - edges);
            positions += meetingRings(rings, MAX_CLOSE_RING_POSITIONS - positions);
            if (edges > 2L * MAX_CLOSE_EDGES) {
                return Value.error(ERROR_TOO_MANY_EDGES_THAT_MEET.formatted(MAX_CLOSE_EDGES));
            }
            if (positions > MAX_CLOSE_RING_POSITIONS) {
                return Value.error(ERROR_TOO_MANY_RINGS_THAT_MEET.formatted(MAX_CLOSE_RING_POSITIONS));
            }
        }
        return null;
    }

    private static List<Coordinate[]> ringsOf(Geometry area) {
        val rings = new ArrayList<Coordinate[]>();
        for (val ring : LinearComponentExtracter.getLines(area)) {
            rings.add(CoordinateArrays.removeRepeatedPoints(((LineString) ring).getCoordinates()));
        }
        return rings;
    }

    private static long meetingEdges(List<Coordinate[]> rings, long limit) {
        val edges = rings.stream().flatMap(ring -> IntStream.range(1, ring.length)
                .mapToObj(i -> new Meeting(new Envelope(ring[i - 1], ring[i]), 1))).toList();
        return work(edges, edges.size(), limit);
    }

    private static long meetingRings(List<Coordinate[]> rings, long limit) {
        val bounds = rings.stream().map(ring -> new Meeting(CoordinateArrays.envelope(ring), ring.length)).toList();
        return work(bounds, bounds.stream().mapToLong(Meeting::weight).sum(), limit);
    }

    /**
     * A bounding rectangle and what each comparison of its content costs.
     */
    private record Meeting(Envelope bounds, int weight) {}

    /**
     * @return the sum of the weights of all ordered pairs that meet, or as much of
     * it as exceeds the limit
     */
    private static long work(List<Meeting> meetings, long weights, long limit) {
        if (weights * (meetings.size() - 1) <= limit) {
            return 0;
        }
        val index = new HPRtree();
        for (val meeting : meetings) {
            index.insert(meeting.bounds(), meeting);
        }
        var work = 0L;
        for (val meeting : meetings) {
            val others = new int[] { -1 };
            index.query(meeting.bounds(), ignored -> others[0]++);
            work += (long) others[0] * meeting.weight();
            if (work > limit) {
                break;
            }
        }
        return work;
    }
}
