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
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.val;
import net.sf.geographiclib.Geodesic;
import net.sf.geographiclib.GeodesicMask;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryCollection;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.geom.Polygon;

import java.util.stream.IntStream;

/**
 * The geodesic distance of a point to a geometry on the WGS 84 ellipsoid, whose
 * edges are straight in longitude and latitude.
 * <p>
 * The distance to all vertices is measured first. An edge can only be nearer
 * than the nearest position so far if the distances to its ends, less its
 * length, allow it. Such an edge is halved until it spans at most a degree.
 * There the distance has at most one minimum, which lies where it stops falling
 * along the edge. The position is found from the direction in which the
 * geodesic arrives.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
final class GeodesicDistance {

    static final String ERROR_EMPTY_DISTANCE                 = "Distances require nonempty geometries.";
    static final String ERROR_NO_POINT                       = "Geodesic distances require a Point as one of the geometries.";
    static final String ERROR_TOO_MANY_GEODESIC_MEASUREMENTS = "Geodesic distance calculation exceeds the maximum of %d measurements.";

    static final int MAX_GEODESIC_MEASUREMENTS = 500_000;

    private static final double ECCENTRICITY_SQUARED = 0.006_694_379_990_141_317;
    private static final double MAX_RADIUS           = 6_399_594.0;
    private static final double MAX_SPAN             = 1.0;
    private static final int    MAX_STEPS            = 40;
    private static final double PRECISION            = 1e-3;

    private final Point point;

    private int    measurements = 0;
    private double nearest      = Double.POSITIVE_INFINITY;

    /**
     * A measured position: its distance from the point in meters and the azimuth in
     * which the geodesic arrives.
     */
    private record Measured(Coordinate position, double distance, double azimuth) {}

    /**
     * @param thisGeometry a geometry
     * @param thatGeometry another geometry
     * @return their distance in meters, or an error if none of them is a point or
     * the search takes too long
     */
    static Value between(Geometry thisGeometry, Geometry thatGeometry) {
        if (hasEmptyMember(thisGeometry) || hasEmptyMember(thatGeometry)) {
            return Value.error(ERROR_EMPTY_DISTANCE);
        }
        if (thisGeometry instanceof Point point) {
            return new GeodesicDistance(point).to(thatGeometry);
        }
        if (thatGeometry instanceof Point point) {
            return new GeodesicDistance(point).to(thisGeometry);
        }
        return Value.error(ERROR_NO_POINT);
    }

    static boolean hasEmptyMember(Geometry geometry) {
        if (geometry instanceof GeometryCollection && !geometry.isEmpty()) {
            return IntStream.range(0, geometry.getNumGeometries()).mapToObj(geometry::getGeometryN)
                    .anyMatch(GeodesicDistance::hasEmptyMember);
        }
        return geometry.isEmpty();
    }

    private Value to(Geometry geometry) {
        measure(geometry);
        if (isExhausted()) {
            return Value.error(ERROR_TOO_MANY_GEODESIC_MEASUREMENTS.formatted(MAX_GEODESIC_MEASUREMENTS));
        }
        return Value.of(nearest);
    }

    private boolean isExhausted() {
        return measurements > MAX_GEODESIC_MEASUREMENTS;
    }

    private void measure(Geometry geometry) {
        switch (geometry) {
        case Point other                   -> measure(other.getCoordinate());
        case LineString line               -> measureLine(line);
        case Polygon polygon               -> measurePolygon(polygon);
        case GeometryCollection collection ->
            IntStream.range(0, collection.getNumGeometries()).mapToObj(collection::getGeometryN).forEach(this::measure);
        default                            -> throw new IllegalArgumentException(GeoJson.ERROR_INVALID_GEOJSON);
        }
    }

    private void measurePolygon(Polygon polygon) {
        if (GeometryRelations.isInOrOn(polygon, point)) {
            nearest = 0.0;
            return;
        }
        measureLine(polygon.getExteriorRing());
        IntStream.range(0, polygon.getNumInteriorRing()).mapToObj(polygon::getInteriorRingN).forEach(this::measureLine);
    }

    private void measureLine(LineString line) {
        val vertices = new Measured[line.getNumPoints()];
        for (var i = 0; i < vertices.length; i++) {
            vertices[i] = measure(line.getCoordinateN(i));
        }
        for (var i = 1; i < vertices.length; i++) {
            searchEdge(vertices[i - 1], vertices[i]);
        }
    }

    private Measured measure(Coordinate position) {
        measurements++;
        val geodesic = Geodesic.WGS84.Inverse(point.getY(), point.getX(), position.y, position.x,
                GeodesicMask.DISTANCE | GeodesicMask.AZIMUTH);
        nearest = Math.min(nearest, geodesic.s12);
        return new Measured(position, geodesic.s12, geodesic.azi2);
    }

    private void searchEdge(Measured from, Measured to) {
        if (isExhausted() || nearest == 0.0 || (from.distance() + to.distance() - longest(from, to)) / 2 >= nearest) {
            return;
        }
        val east  = to.position().x - from.position().x;
        val north = to.position().y - from.position().y;
        if (Math.max(Math.abs(east), Math.abs(north)) > MAX_SPAN) {
            val middle = measure(along(from, to, 0.5));
            searchEdge(from, middle);
            searchEdge(middle, to);
        } else {
            searchShortEdge(from, to, east, north);
        }
    }

    /**
     * Finds where the distance stops falling by false position on its slope.
     * Halving the slope of an end that stays keeps both ends moving.
     */
    private void searchShortEdge(Measured from, Measured to, double east, double north) {
        var start   = from;
        var end     = to;
        var falling = slope(start, east, north);
        var rising  = slope(end, east, north);
        for (var step = 0; step < MAX_STEPS; step++) {
            if (falling >= 0.0 || rising <= 0.0 || longest(start, end) < PRECISION) {
                return;
            }
            val next = measure(along(start, end, falling / (falling - rising)));
            if (Math.min(longest(start, next), longest(next, end)) < PRECISION) {
                return;
            }
            val slope = slope(next, east, north);
            if (slope < 0.0) {
                start    = next;
                falling  = slope;
                rising  /= 2;
            } else {
                end      = next;
                rising   = slope;
                falling /= 2;
            }
        }
    }

    private static Coordinate along(Measured from, Measured to, double share) {
        val start = from.position();
        val end   = to.position();
        return new Coordinate(start.x + (end.x - start.x) * share, start.y + (end.y - start.y) * share);
    }

    /**
     * @return how fast half the square of the distance changes at a position in the
     * direction of an edge, up to a factor
     */
    private static double slope(Measured measured, double east, double north) {
        val latitude = Math.toRadians(measured.position().y);
        val sine     = Math.sin(latitude);
        val scaled   = east * Math.cos(latitude);
        val meridian = north * (1 - ECCENTRICITY_SQUARED) / (1 - ECCENTRICITY_SQUARED * sine * sine);
        val azimuth  = Math.toRadians(measured.azimuth());
        return measured.distance() * (scaled * Math.sin(azimuth) + meridian * Math.cos(azimuth));
    }

    /**
     * @return a length in meters that the edge between two positions does not exceed
     */
    private static double longest(Measured from, Measured to) {
        val start  = from.position();
        val end    = to.position();
        val lowest = start.y < 0 == end.y < 0 ? Math.min(Math.abs(start.y), Math.abs(end.y)) : 0.0;
        val east   = (end.x - start.x) * Math.cos(Math.toRadians(lowest));
        return MAX_RADIUS * Math.toRadians(Math.hypot(east, end.y - start.y));
    }
}
