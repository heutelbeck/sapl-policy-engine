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

import static io.sapl.functions.geo.GeographicFunctionLibrary.ERROR_DISTANCE_COMPARISON_LIMIT;
import static io.sapl.functions.geo.GeographicFunctionLibrary.MAX_PAIRWISE_COMPARISONS;
import static io.sapl.functions.geo.GeographicFunctionLibrary.geodesicDistance;
import static io.sapl.functions.geo.GeographicFunctionLibrary.isWithinDistance;
import static io.sapl.functions.geo.GeographicFunctionLibrary.isWithinGeodesicDistance;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.assertj.core.api.Assertions.withinPercentage;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import net.sf.geographiclib.Geodesic;

@DisplayName("Distances of the geographic function library")
class GeographicFunctionLibraryDistanceTests {

    private static final double          METERS_PER_DEGREE = 111_200.0;
    private static final GeometryFactory FACTORY           = new GeometryFactory();
    private static final int             SAMPLES           = 4_000;

    private static final Value TOO_MUCH_WORK = Value
            .error(ERROR_DISTANCE_COMPARISON_LIMIT.formatted(MAX_PAIRWISE_COMPARISONS));

    @Nested
    @DisplayName("Geodesic distance to an edge that is straight in longitude and latitude")
    class GeodesicDistanceTests {

        static Stream<Arguments> edges() {
            return Stream.of(0, 50, 70, 85).flatMap(latitude -> Stream.of(1, 100, 1000)
                    .flatMap(kilometers -> Stream.of(0, 45, 90).map(angle -> arguments(latitude, kilometers, angle))));
        }

        @ParameterizedTest(name = "latitude {0}, {1} km, {2} degrees from the parallel")
        @MethodSource("edges")
        @DisplayName("is the sampled minimum, from points up to half the edge length away, in both argument orders")
        void whenPointIsNearAnEdgeThenDistanceIsTheSampledMinimum(double latitude, double kilometers, double angle) {
            val halfHeight = kilometers * 500 / METERS_PER_DEGREE * Math.sin(Math.toRadians(angle));
            val halfWidth  = kilometers * 500 / METERS_PER_DEGREE * Math.cos(Math.toRadians(angle))
                    / Math.cos(Math.toRadians(latitude));
            val from       = rounded(new Coordinate(10 - halfWidth, latitude - halfHeight));
            val to         = rounded(new Coordinate(10 + halfWidth, latitude + halfHeight));
            val edge       = line(from, to);
            for (val azimuth : new int[] { 15, 60, 105, 150, -15, -60, -105, -150 }) {
                for (val share : new double[] { 0.01, 0.1, 0.5 }) {
                    val position = moved(at(from, to, 0.4), azimuth, share * kilometers * 1000);
                    val expected = sampledDistance(position, from, to);
                    assertThat(meters(geodesicDistance(point(position), edge)))
                            .isCloseTo(expected, withinPercentage(1e-3))
                            .isCloseTo(meters(geodesicDistance(edge, point(position))), within(1e-3));
                }
            }
        }

        @Test
        @DisplayName("is found at the other component when only that one is near on the ground")
        void whenComponentsDifferInLongitudeAndLatitudeThenNearestOnTheGroundCounts() {
            val east       = new Coordinate(11.5, 60);
            val north      = new Coordinate(10, 61);
            val position   = new Coordinate(10, 60);
            val components = geoJson(FACTORY.createMultiPointFromCoords(new Coordinate[] { east, north }));

            assertThat(meters(geodesicDistance(point(position), components))).isCloseTo(meters(position, east),
                    within(1e-3));
        }

        @ParameterizedTest(name = "{0}")
        @CsvSource({ "-179.9, 0, 179.9, -1, 179.9, 1", "-179.9, 60, 179, 60, 180, 60", "180, 5, -180, 0, -180, 4" })
        @DisplayName("across the antimeridian is the sampled minimum")
        void whenPointIsAcrossTheAntimeridianThenDistanceIsTheSampledMinimum(double longitude, double latitude,
                double fromLongitude, double fromLatitude, double toLongitude, double toLatitude) {
            val from     = new Coordinate(fromLongitude, fromLatitude);
            val to       = new Coordinate(toLongitude, toLatitude);
            val position = new Coordinate(longitude, latitude);

            assertThat(meters(geodesicDistance(point(position), line(from, to))))
                    .isCloseTo(sampledDistance(position, from, to), withinPercentage(1e-3));
        }

        @Test
        @DisplayName("to an edge all around a pole is found beyond the pole")
        void whenEdgeSurroundsThePoleThenDistanceIsTheSampledMinimum() {
            val from     = new Coordinate(-180, 85);
            val to       = new Coordinate(180, 86);
            val position = new Coordinate(-100, 89);

            assertThat(meters(geodesicDistance(point(position), line(from, to))))
                    .isCloseTo(sampledDistance(position, from, to), within(0.1));
        }

        @Test
        @DisplayName("needs a point")
        void whenNoGeometryIsAPointThenError() {
            val line   = line(new Coordinate(10.9, 50.2), new Coordinate(10.6, 50.4));
            val points = geoJson(FACTORY.createMultiPointFromCoords(new Coordinate[] { new Coordinate(1, 2) }));

            assertThat(new Value[] { geodesicDistance(line, line), geodesicDistance(points, line),
                    isWithinGeodesicDistance(line, points, Value.of(1)) })
                    .containsOnly(Value.error(GeodesicDistance.ERROR_NO_POINT));
        }

        @ParameterizedTest(name = "point at longitude {0}, latitude {1}")
        @CsvSource({ "10, 90", "-180, 90", "10, -90" })
        @DisplayName("from a pole is the distance to the edge point next to the pole")
        void whenPointIsAPoleThenDistanceFollowsTheMeridian(double longitude, double latitude) {
            val next     = new Coordinate(100, latitude * 8 / 9);
            val edge     = line(next, new Coordinate(120, latitude * 7 / 9));
            val position = new Coordinate(longitude, latitude);

            assertThat(meters(geodesicDistance(point(position), edge))).isCloseTo(meters(position, next), within(1.0));
        }

        @Test
        @DisplayName("is zero at a pole, inside a polygon and on its edge at the antimeridian")
        void whenPointIsCoveredThenDistanceIsZero() {
            val polar = geoJson(
                    FACTORY.createPolygon(new Coordinate[] { new Coordinate(-180, 80), new Coordinate(180, 80),
                            new Coordinate(180, 90), new Coordinate(-180, 90), new Coordinate(-180, 80) }));

            assertThat(Stream.of(new Coordinate(0, 90), new Coordinate(0, 85), new Coordinate(180, 85))
                    .map(position -> meters(geodesicDistance(point(position), polar))))
                    .allSatisfy(distance -> assertThat(distance).isCloseTo(0.0, within(1e-3)));
        }

        @Test
        @DisplayName("to a point across the antimeridian is the short way")
        void whenPointsAreOnBothSidesOfTheAntimeridianThenDistanceIsTheShortWay() {
            val west = new Coordinate(179.5, 10);
            val east = new Coordinate(-179.5, 10);

            assertThat(meters(geodesicDistance(point(west), point(east)))).isCloseTo(meters(west, east), within(1e-6));
        }
    }

    @Nested
    @DisplayName("Proximity to a fence")
    class ProximityTests {

        @Test
        @DisplayName("a point 950 m from a slanted fence at latitude 50 is within 1000 m, and not within 900 m")
        void whenPointIsCloserThanThresholdThenWithin() {
            val from     = new Coordinate(10, 50);
            val to       = new Coordinate(10.1, 50.1);
            val fence    = geoJson(FACTORY
                    .createPolygon(new Coordinate[] { from, to, new Coordinate(10, 50.1), new Coordinate(10, 50) }));
            val position = moved(at(from, to, 0.5), 122.7, 950);

            assertThat(sampledDistance(position, from, to)).isBetween(940.0, 951.0);
            assertThat(isWithinGeodesicDistance(point(position), fence, Value.of(1000))).isEqualTo(Value.TRUE);
            assertThat(isWithinGeodesicDistance(point(position), fence, Value.of(900))).isEqualTo(Value.FALSE);
        }
    }

    @Nested
    @DisplayName("Work bound")
    class WorkBoundTests {

        static Stream<Arguments> functions() {
            return Stream.of(function("distance", GeographicFunctionLibrary::distance),
                    function("isWithinDistance", (first, second) -> isWithinDistance(first, second, Value.of(1))));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("functions")
        @DisplayName("refuses more pairs of positions than the limit and accepts the limit")
        void whenPairsExceedLimitThenError(String name, DistanceFunction function) {
            val atLimit = arc(999, 0);

            assertThat(function.apply(atLimit, arc(999, 1))).isNotInstanceOf(ErrorValue.class);
            assertThat(function.apply(atLimit, arc(1_000, 1))).isEqualTo(TOO_MUCH_WORK);
        }

        @Test
        @DisplayName("accepts a point against a polygon of 50000 vertices")
        void whenPointMeetsLargePolygonThenDistance() {
            val polygon = geoJson(FACTORY.createPolygon(ring(50_000)));

            assertThat(geodesicDistance(point(new Coordinate(0, 0)), polygon)).isEqualTo(Value.of(0.0));
            assertThat(meters(geodesicDistance(point(new Coordinate(3, 0)), polygon))).isCloseTo(222638.98158654713,
                    within(0.01));
        }

        @Test
        @DisplayName("refuses a geodesic distance to a geometry of too many long edges")
        void whenManyLongEdgesAreCandidatesThenError() {
            val zigzag = line(IntStream.range(0, 3_000)
                    .mapToObj(index -> new Coordinate(index % 2 == 0 ? -180 : 180, 60)).toArray(Coordinate[]::new));

            assertThat(geodesicDistance(point(new Coordinate(0, 89.9)), zigzag))
                    .isEqualTo(Value.error(GeodesicDistance.ERROR_TOO_MANY_GEODESIC_MEASUREMENTS
                            .formatted(GeodesicDistance.MAX_GEODESIC_MEASUREMENTS)));
        }
    }

    private static Arguments function(String name, DistanceFunction function) {
        return arguments(name, function);
    }

    private static ObjectValue geoJson(Geometry geometry) {
        return (ObjectValue) GeoJson.write(geometry);
    }

    private static ObjectValue point(Coordinate position) {
        return geoJson(FACTORY.createPoint(position));
    }

    private static ObjectValue line(Coordinate... positions) {
        return geoJson(FACTORY.createLineString(positions));
    }

    private static ObjectValue arc(int edges, double latitude) {
        return line(coordinates(edges + 1, latitude));
    }

    private static Coordinate[] coordinates(int count, double latitude) {
        return IntStream.range(0, count).mapToObj(index -> new Coordinate(index * 0.001, latitude))
                .toArray(Coordinate[]::new);
    }

    private static Coordinate[] ring(int edges) {
        return IntStream.rangeClosed(0, edges).mapToObj(index -> {
            val angle = 2 * Math.PI * (index % edges) / edges;
            return new Coordinate(Math.cos(angle), Math.sin(angle));
        }).toArray(Coordinate[]::new);
    }

    private static double meters(Value distance) {
        assertThat(distance).isInstanceOf(NumberValue.class);
        return ((NumberValue) distance).value().doubleValue();
    }

    private static double meters(Coordinate from, Coordinate to) {
        return Geodesic.WGS84.Inverse(from.y, from.x, to.y, to.x).s12;
    }

    private static Coordinate moved(Coordinate from, double azimuth, double meters) {
        val destination = Geodesic.WGS84.Direct(from.y, from.x, azimuth, meters);
        return rounded(new Coordinate(destination.lon2, destination.lat2));
    }

    // Written coordinates have eight decimals.
    private static Coordinate rounded(Coordinate position) {
        return new Coordinate(Math.floor(position.x * 1e8 + 0.5) / 1e8, Math.floor(position.y * 1e8 + 0.5) / 1e8);
    }

    private static Coordinate at(Coordinate from, Coordinate to, double share) {
        return new Coordinate(from.x + share * (to.x - from.x), from.y + share * (to.y - from.y));
    }

    private static double sampledDistance(Coordinate position, Coordinate from, Coordinate to) {
        val coarse  = closestSample(position, from, to);
        val step    = 1.0 / SAMPLES;
        val start   = at(from, to, Math.max(0, coarse - step));
        val end     = at(from, to, Math.min(1, coarse + step));
        val closest = closestSample(position, start, end);
        return meters(position, at(start, end, closest));
    }

    private static double closestSample(Coordinate position, Coordinate from, Coordinate to) {
        var closest = 0.0;
        var minimum = Double.POSITIVE_INFINITY;
        for (int sample = 0; sample <= SAMPLES; sample++) {
            val share    = (double) sample / SAMPLES;
            val distance = meters(position, at(from, to, share));
            if (distance < minimum) {
                minimum = distance;
                closest = share;
            }
        }
        return closest;
    }

    @FunctionalInterface
    interface DistanceFunction {
        Value apply(ObjectValue first, ObjectValue second);
    }

}
