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

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.functions.geo.GeodesicCircle.ERROR_CENTER_OUT_OF_RANGE;
import static io.sapl.functions.geo.GeodesicCircle.ERROR_NOT_AN_AREA;
import static io.sapl.functions.geo.GeodesicCircle.ERROR_RADIUS_OUT_OF_RANGE;
import static io.sapl.functions.geo.GeodesicCircle.MAX_RADIUS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Circles with a radius in meters")
class GeodesicCircleTests {

    private static final double ROUNDING = 0.002;

    @ParameterizedTest(name = "at {0}, {1} with {2} meters")
    @CsvSource({ "7.48, 51.36, 100", "0, 0, 1000000", "-120, 45, 1000000", "25.7, 71.1, 50000", "170, -80, 100000",
            "0, 89, 100000" })
    @DisplayName("the polygon is inside of the circle and hardly smaller")
    void whenCircleIsAPolygonThenItIsInsideOfTheCircle(double longitude, double latitude, double radius) {
        val circle = (ObjectValue) GeodesicCircle.polygon(longitude, latitude, radius);
        val center = point(longitude, latitude);
        assertThat(cornersAndMiddles(circle)).hasSize(257).allSatisfy(position -> assertThat(
                ((NumberValue) GeographicFunctionLibrary.geodesicDistance(center, position)).value().doubleValue())
                .isBetween(radius * 0.98, radius + ROUNDING));
        assertThat(GeographicFunctionLibrary.contains(circle, center)).isEqualTo(Value.TRUE);
    }

    static Stream<Arguments> refusedCircles() {
        val radius = Value.error(ERROR_RADIUS_OUT_OF_RANGE.formatted(MAX_RADIUS));
        val center = Value.error(ERROR_CENTER_OUT_OF_RANGE);
        val noArea = Value.error(ERROR_NOT_AN_AREA);
        return Stream.of(arguments("across the antimeridian", 179.999, 0.0, 1000.0, noArea),
                arguments("on the antimeridian", -180.0, 0.0, 10.0, noArea),
                arguments("around a pole", 7.0, 89.999, 1000.0, noArea),
                arguments("on a pole", 0.0, -90.0, 10.0, noArea),
                arguments("beyond the antimeridian", 181.0, 0.0, 10.0, center),
                arguments("without a latitude", 0.0, Double.NaN, 10.0, center),
                arguments("without an extent", 0.0, 0.0, 0.0, radius),
                arguments("without a radius", 0.0, 0.0, Double.NaN, radius),
                arguments("too large", 0.0, 0.0, MAX_RADIUS + 1.0, radius));
    }

    @MethodSource("refusedCircles")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a circle that is no polygon is refused")
    void whenCircleCannotBeAPolygonThenError(String name, double longitude, double latitude, double radius,
            Value expected) {
        assertThat(GeodesicCircle.polygon(longitude, latitude, radius)).isEqualTo(expected);
    }

    private static Stream<ObjectValue> cornersAndMiddles(ObjectValue circle) {
        val corners = ((ArrayValue) ((ArrayValue) circle.getOrDefault("coordinates", Value.EMPTY_ARRAY)).getFirst())
                .stream().map(ArrayValue.class::cast).toList();
        val middles = IntStream.range(1, corners.size())
                .mapToObj(i -> point((ordinate(corners.get(i - 1), 0) + ordinate(corners.get(i), 0)) / 2,
                        (ordinate(corners.get(i - 1), 1) + ordinate(corners.get(i), 1)) / 2));
        return Stream.concat(corners.stream().map(corner -> point(ordinate(corner, 0), ordinate(corner, 1))), middles);
    }

    private static double ordinate(ArrayValue position, int index) {
        return ((NumberValue) position.get(index)).value().doubleValue();
    }

    private static ObjectValue point(double longitude, double latitude) {
        return ObjectValue.builder().put("type", Value.of("Point"))
                .put("coordinates", Value.ofArray(Value.of(longitude), Value.of(latitude))).build();
    }
}
