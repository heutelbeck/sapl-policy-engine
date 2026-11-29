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
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Arrays;
import java.util.Collections;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.GeoJson.ERROR_GEOMETRY_INPUT_TOO_LARGE;
import static io.sapl.functions.geo.GeoJson.ERROR_GEOMETRY_TOO_COMPLEX;
import static io.sapl.functions.geo.GeoJson.ERROR_INVALID_GEOJSON;
import static io.sapl.functions.geo.GeoJson.ERROR_NESTING_TOO_DEEP;
import static io.sapl.functions.geo.GeoJson.MAX_GEOMETRY_COUNT;
import static io.sapl.functions.geo.GeoJson.MAX_GEOMETRY_VERTICES;
import static io.sapl.functions.geo.GeoJson.MAX_GEO_INPUT_BYTES;
import static io.sapl.functions.geo.GeoJson.MAX_NESTING_DEPTH;
import static io.sapl.functions.geo.GeodesicDistance.ERROR_EMPTY_DISTANCE;
import static io.sapl.functions.geo.GeometryBuffer.ERROR_BUFFER_WIDTH_OUT_OF_RANGE;
import static io.sapl.functions.geo.GeometryBuffer.ERROR_BUFFER_WIDTH_TOO_SMALL;
import static io.sapl.functions.geo.GeometryBuffer.ERROR_TOO_MANY_BUFFERED_EDGES;
import static io.sapl.functions.geo.GeometryBuffer.MAX_BUFFERED_EDGES;
import static io.sapl.functions.geo.GeometryBuffer.MAX_CROSSINGS;
import static io.sapl.functions.geo.GeometryBuffer.MAX_EXTENT_IN_WIDTHS;
import static io.sapl.functions.geo.GeometryBuffer.MAX_WIDTH;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_CLOSE_EDGES;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_COMPARISONS;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_CROSSINGS;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_STEPS;
import static io.sapl.functions.geo.GeometryWork.MAX_CLOSE_EDGES;
import static io.sapl.functions.geo.GeometryWork.MAX_COMPARISON_STEPS;
import static io.sapl.functions.geo.GeometryWork.MAX_CROSSING_EDGES;
import static io.sapl.functions.geo.GeometryWork.MAX_PAIRWISE_COMPARISONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("Geographic limits and diagnostics")
class GeographicFunctionLibraryDiagnosticsTests {

    private static final ObjectValue POINT       = (ObjectValue) json("""
            { "type": "Point", "coordinates": [1, 2] }""");
    private static final Value       TOO_COMPLEX = Value
            .error(ERROR_GEOMETRY_TOO_COMPLEX.formatted(MAX_GEOMETRY_VERTICES, MAX_GEOMETRY_COUNT));

    @ParameterizedTest(name = "{0}")
    @DisplayName("the distance to an empty geometry is an error and never within any distance")
    @ValueSource(strings = { """
            { "type": "GeometryCollection", "geometries": [] }""", """
            { "type": "LineString", "coordinates": [] }""", """
            { "type": "Polygon", "coordinates": [] }""" })
    void whenGeometryIsEmptyThenDistancesAreErrors(String emptyGeometry) {
        val empty    = (ObjectValue) json(emptyGeometry);
        val expected = Value.error(ERROR_EMPTY_DISTANCE);
        assertThat(new Value[] { GeographicFunctionLibrary.isWithinDistance(empty, POINT, Value.of(5)),
                GeographicFunctionLibrary.isWithinDistance(POINT, empty, Value.of(5)),
                GeographicFunctionLibrary.distance(empty, POINT), GeographicFunctionLibrary.distance(POINT, empty) })
                .containsOnly(expected);
    }

    static Stream<Arguments> exceededLimits() {
        val tooManyPoints = new ObjectValue[MAX_GEOMETRY_COUNT + 1];
        Arrays.fill(tooManyPoints, POINT);
        val collection  = collectionOf(1001);
        val comparisons = Value.error(ERROR_TOO_MANY_COMPARISONS.formatted(MAX_PAIRWISE_COMPARISONS));
        val nesting     = Value.error(ERROR_NESTING_TOO_DEEP.formatted(MAX_NESTING_DEPTH));
        val steps       = Value.error(ERROR_TOO_MANY_STEPS.formatted(MAX_COMPARISON_STEPS));
        val crossings   = Value.error(ERROR_TOO_MANY_CROSSINGS.formatted(MAX_CROSSING_EDGES));
        val closeEdges  = Value.error(ERROR_TOO_MANY_CLOSE_EDGES.formatted(MAX_CLOSE_EDGES));
        val tooNarrow   = Value.error(ERROR_BUFFER_WIDTH_TOO_SMALL.formatted(MAX_EXTENT_IN_WIDTHS));
        val bytes       = Value.error(ERROR_GEOMETRY_INPUT_TOO_LARGE.formatted(MAX_GEO_INPUT_BYTES));
        return Stream.of(
                limit("vertices", TOO_COMPLEX, () -> GeographicFunctionLibrary.length(line(MAX_GEOMETRY_VERTICES + 1))),
                limit("members", TOO_COMPLEX,
                        () -> GeographicFunctionLibrary.area(collectionOf(MAX_GEOMETRY_COUNT + 1))),
                limit("members of members", TOO_COMPLEX,
                        () -> GeographicFunctionLibrary.area(collection(collectionOf(MAX_GEOMETRY_COUNT / 2),
                                collectionOf(MAX_GEOMETRY_COUNT / 2)))),
                limit("members of a bag", TOO_COMPLEX, () -> GeographicFunctionLibrary.geometryBag(tooManyPoints)),
                limit("elements of a bag", TOO_COMPLEX,
                        () -> GeographicFunctionLibrary.flattenGeometryBag(new ArrayValue(tooManyPoints))),
                limit("vertices of a bag", TOO_COMPLEX,
                        () -> GeographicFunctionLibrary.geometryBag(line(60_000), line(60_000))),
                limit("vertices of a buffer", TOO_COMPLEX,
                        () -> GeographicFunctionLibrary.buffer(multiPoint(4_000), (NumberValue) Value.of(0.01))),
                limit("nesting", nesting, () -> GeographicFunctionLibrary.area(nested(MAX_NESTING_DEPTH + 1))),
                limit("nesting in WKT", nesting,
                        () -> GeographicFunctionLibrary
                                .wktToGeoJSON(Value.of("GEOMETRYCOLLECTION(".repeat(MAX_NESTING_DEPTH + 1)
                                        + "POINT (1 1)" + ")".repeat(MAX_NESTING_DEPTH + 1)))),
                limit("bytes of WKT", bytes,
                        () -> GeographicFunctionLibrary
                                .wktToGeoJSON(Value.of("POINT(1 1)" + " ".repeat(MAX_GEO_INPUT_BYTES)))),
                limit("pairs in subset", comparisons, () -> GeographicFunctionLibrary.subset(collection, collection)),
                limit("pairs in atLeastOneMemberOf", comparisons,
                        () -> GeographicFunctionLibrary.atLeastOneMemberOf(collection, collection)),
                limit("pairs in covers", comparisons, () -> GeographicFunctionLibrary.covers(collection, collection)),
                limit("pairs in intersects", comparisons,
                        () -> GeographicFunctionLibrary.intersects(collection, collection)),
                limit("steps of points in an area", steps,
                        () -> GeographicFunctionLibrary.covers(zigzag(90_000), multiPoint(4_000))),
                limit("steps of lines", steps,
                        () -> GeographicFunctionLibrary.intersects(
                                collection(Collections.nCopies(800, line(2)).toArray(Value[]::new)),
                                collection(Collections.nCopies(800, line(2)).toArray(Value[]::new)))),
                limit("steps of equality", steps,
                        () -> GeographicFunctionLibrary.atLeastOneMemberOf(
                                collection(Collections.nCopies(800, line(2)).toArray(Value[]::new)),
                                collection(Collections.nCopies(800, line(2)).toArray(Value[]::new)))),
                limit("edges of lines that cross", closeEdges,
                        () -> GeographicFunctionLibrary.crosses(zigzag(4), crossing(1_100))),
                limit("crossings of an overlay", crossings,
                        () -> GeographicFunctionLibrary.intersection(zigzag(700), crossing(350))),
                limit("crossings of a buffer", Value.error(ERROR_TOO_MANY_CROSSINGS.formatted(MAX_CROSSINGS)),
                        () -> GeographicFunctionLibrary.buffer(crossing(60), (NumberValue) json("0.001"))),
                limit("edges of a buffer", Value.error(ERROR_TOO_MANY_BUFFERED_EDGES.formatted(MAX_BUFFERED_EDGES)),
                        () -> GeographicFunctionLibrary.buffer(line(MAX_BUFFERED_EDGES + 2),
                                (NumberValue) Value.of(1))),
                limit("narrow buffer", tooNarrow,
                        () -> GeographicFunctionLibrary.buffer(POINT, (NumberValue) json("0.00000009"))),
                limit("narrow buffer of a long line", tooNarrow,
                        () -> GeographicFunctionLibrary.buffer(line(100), (NumberValue) json("0.00004"))),
                limit("buffer width", Value.error(ERROR_BUFFER_WIDTH_OUT_OF_RANGE.formatted(MAX_WIDTH)),
                        () -> GeographicFunctionLibrary.buffer(POINT, (NumberValue) json("1e400"))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("exceededLimits")
    @DisplayName("an exceeded limit is an error that names the limit")
    void whenLimitIsExceededThenErrorNamesTheLimit(String name, Value expected, Supplier<Value> call) {
        assertThat(call.get()).isEqualTo(expected);
    }

    @Test
    @DisplayName("geometries at the nesting limit are read")
    void whenNestingIsAtTheLimitThenGeometryIsRead() {
        assertThat(GeographicFunctionLibrary.area(nested(MAX_NESTING_DEPTH))).isEqualTo(Value.of(0));
    }

    @Test
    @DisplayName("a member that is not read must not hide an error or undefined")
    void whenExtraMemberIsNoJsonThenError() {
        assertThat(Stream.of(Value.UNDEFINED, Value.error("Sensor failed."), Value.ofArray(Value.UNDEFINED))
                .map(GeographicFunctionLibraryDiagnosticsTests::pointWith).map(GeographicFunctionLibrary::area))
                .containsOnly(Value.error(ERROR_INVALID_GEOJSON));
    }

    @Test
    @DisplayName("an ordinate beyond the range of doubles is an error")
    void whenOrdinateHasNoDoubleThenError() {
        assertThat(GeographicFunctionLibrary.area((ObjectValue) json("""
                { "type": "Point", "coordinates": [1e400, 0] }"""))).isInstanceOf(ErrorValue.class);
    }

    private static Arguments limit(String name, Value expected, Supplier<Value> call) {
        return arguments(name, expected, call);
    }

    private static ObjectValue pointWith(Value note) {
        return ObjectValue.builder().put("type", Value.of("Point")).put("coordinates", positions(1).getFirst())
                .put("note", note).build();
    }

    private static ArrayValue positions(int count) {
        return Value.ofArray(IntStream.range(0, count)
                .mapToObj(i -> Value.ofArray(Value.of(i % 100 * 0.5), Value.of(i / 100 * 0.05))).toArray(Value[]::new));
    }

    private static ObjectValue line(int count) {
        return geometry("LineString", "coordinates", positions(count));
    }

    private static ObjectValue multiPoint(int count) {
        return geometry("MultiPoint", "coordinates", positions(count));
    }

    private static Value position(double x, double y) {
        return Value.ofArray(Value.of(x), Value.of(y));
    }

    /**
     * An area with an edge of short segments that go up and down.
     */
    private static ObjectValue zigzag(int count) {
        val edge = IntStream.range(0, count).mapToObj(i -> position((double) i / count, i % 2 == 0 ? 0 : -1));
        val rest = Stream.of(position(1, 0), position(1, 50), position(-0.1, 50), position(0, 0));
        val ring = Value.ofArray(Stream.concat(edge, rest).toArray(Value[]::new));
        return geometry("Polygon", "coordinates", new ArrayValue(new Value[] { ring }));
    }

    /**
     * Lines of which each half crosses the other.
     */
    private static ObjectValue crossing(int count) {
        val lines = IntStream.range(0, 2 * count).mapToObj(i -> {
            val at = (i % count + 0.5) / count;
            return i < count ? Value.ofArray(position(0, at - 1), position(1, at - 1))
                    : Value.ofArray(position(at, -1), position(at, 0));
        });
        return geometry("MultiLineString", "coordinates", Value.ofArray(lines.toArray(Value[]::new)));
    }

    private static ObjectValue collectionOf(int count) {
        return collection(Collections.nCopies(count, POINT).toArray(Value[]::new));
    }

    private static ObjectValue collection(Value... members) {
        return geometry("GeometryCollection", "geometries", Value.ofArray(members));
    }

    private static ObjectValue nested(int depth) {
        var geometry = POINT;
        for (var i = 0; i < depth; i++) {
            geometry = collection(geometry);
        }
        return geometry;
    }

    private static ObjectValue geometry(String type, String content, Value parts) {
        return ObjectValue.builder().put("type", Value.of(type)).put(content, parts).build();
    }
}
