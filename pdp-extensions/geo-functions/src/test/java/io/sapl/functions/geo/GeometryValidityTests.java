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

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Collections;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.GeometryValidity.ERROR_INVALID_GEOMETRY;
import static io.sapl.functions.geo.GeometryValidity.ERROR_TOO_MANY_EDGES_THAT_MEET;
import static io.sapl.functions.geo.GeometryValidity.ERROR_TOO_MANY_RINGS_THAT_MEET;
import static io.sapl.functions.geo.GeometryValidity.MAX_CLOSE_EDGES;
import static io.sapl.functions.geo.GeometryValidity.MAX_CLOSE_RING_POSITIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Validity of areas")
class GeometryValidityTests {

    private static final ObjectValue POINT = (ObjectValue) json("""
            { "type": "Point", "coordinates": [0, 0] }""");

    static Stream<Arguments> detailedAreas() {
        return Stream.of(arguments("a circle", polygon(circle(90_000))), arguments("squares", squares(6_000)),
                arguments("teeth", teeth(600)), arguments("holes in the bend of others", nestedHoles(40)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("detailedAreas")
    @DisplayName("detailed areas are valid")
    void whenAreaIsDetailedThenItIsValidated(String name, String area) {
        assertThat(GeographicFunctionLibrary.isValid((ObjectValue) json(area))).isEqualTo(Value.TRUE);
    }

    static Stream<Arguments> areasOutOfReach() {
        val rings = circle(8) + "," + String.join(",", Collections.nCopies(9_000, circle(8)));
        return Stream.of(
                arguments("close edges", teeth(3_000),
                        Value.error(ERROR_TOO_MANY_EDGES_THAT_MEET.formatted(MAX_CLOSE_EDGES))),
                arguments("close edges of many rings", polygon(rings),
                        Value.error(ERROR_TOO_MANY_EDGES_THAT_MEET.formatted(MAX_CLOSE_EDGES))),
                arguments("close rings", nestedHoles(4_000),
                        Value.error(ERROR_TOO_MANY_RINGS_THAT_MEET.formatted(MAX_CLOSE_RING_POSITIONS))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("areasOutOfReach")
    @DisplayName("areas that take too long to validate are refused")
    void whenAreaCannotBeValidatedInTimeThenError(String name, String area, Value expected) {
        val geometry = (ObjectValue) json(area);
        assertThat(new Value[] { GeographicFunctionLibrary.isValid(geometry),
                GeographicFunctionLibrary.covers(geometry, POINT), GeographicFunctionLibrary.union(geometry) })
                .containsOnly(expected);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidAreas")
    @DisplayName("an area that is not valid is named as the reason of an error")
    void whenAreaIsInvalidThenErrorNamesIt(String name, String area) {
        val geometry = (ObjectValue) json(area);
        assertThat(new Value[] { GeographicFunctionLibrary.covers(geometry, POINT),
                GeographicFunctionLibrary.geodesicDistance(POINT, geometry),
                GeographicFunctionLibrary.union(geometry, geometry), GeographicFunctionLibrary.area(geometry) })
                .containsOnly(Value.error(ERROR_INVALID_GEOMETRY));
    }

    static Stream<Arguments> invalidAreas() {
        return Stream.of(arguments("a bow tie", polygon("[[0,0],[10,10],[10,0],[0,10],[0,0]]")),
                arguments("a hole outside", polygon(circle(8) + ",[[5,5],[6,5],[6,6],[5,5]]")));
    }

    private static String polygon(String rings) {
        return "{\"type\":\"Polygon\",\"coordinates\":[%s]}".formatted(rings);
    }

    private static String circle(int corners) {
        return IntStream.rangeClosed(0, corners).mapToObj(i -> {
            val angle = i % corners * 2 * Math.PI / corners;
            return "[%s,%s]".formatted(Math.cos(angle), Math.sin(angle));
        }).collect(Collectors.joining(",", "[", "]"));
    }

    private static String squares(int count) {
        return IntStream.range(0, count).mapToObj(i -> {
            val x = i % 100;
            val y = i / 100;
            return "[[[%1$d,%2$d],[%1$d.5,%2$d],[%1$d.5,%2$d.5],[%1$d,%2$d.5],[%1$d,%2$d]]]".formatted(x, y);
        }).collect(Collectors.joining(",", "{\"type\":\"MultiPolygon\",\"coordinates\":[", "]}"));
    }

    /**
     * Thin teeth side by side. The bounding rectangles of each two teeth meet.
     */
    private static String teeth(int count) {
        val corners = IntStream.range(0, count).mapToObj(i -> {
            val start = (double) i / count;
            return String.format(Locale.ROOT, "[%s,%s],[%s,%s]", start, -start, start + 1 + 0.25 / count, 1 - start);
        }).collect(Collectors.joining(","));
        return polygon("[" + corners + ",[1,-1],[0,-1.5],[0,0]]");
    }

    /**
     * Angular holes, each in the bend of the one before.
     */
    private static String nestedHoles(int count) {
        val scale = 80.0 / (2 * count);
        val holes = IntStream.range(0, count).mapToObj(i -> {
                      val start = i * scale;
                      val end   = (2 * count - 1) * scale;
                      val bend  = (i + 0.25) * scale;
                      return "[[%1$s,%1$s],[%2$s,%1$s],[%2$s,%3$s],[%3$s,%3$s],[%3$s,%2$s],[%1$s,%2$s],[%1$s,%1$s]]"
                              .formatted(start, end, bend);
                  })
                .collect(Collectors.joining(","));
        return polygon("[[-1,-1],[80,-1],[80,80],[-1,80],[-1,-1]]," + holes);
    }
}
