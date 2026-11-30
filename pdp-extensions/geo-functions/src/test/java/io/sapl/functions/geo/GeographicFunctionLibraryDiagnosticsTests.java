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
import static io.sapl.functions.geo.ComparisonWork.ERROR_TOO_MANY_STEPS;
import static io.sapl.functions.geo.ComparisonWork.MAX_COMPARISON_STEPS;
import static io.sapl.functions.geo.GeoJson.ERROR_GEOMETRY_INPUT_TOO_LARGE;
import static io.sapl.functions.geo.GeoJson.ERROR_GEOMETRY_TOO_COMPLEX;
import static io.sapl.functions.geo.GeoJson.ERROR_INVALID_GEOJSON;
import static io.sapl.functions.geo.GeoJson.ERROR_NESTING_TOO_DEEP;
import static io.sapl.functions.geo.GeoJson.MAX_GEOMETRY_COUNT;
import static io.sapl.functions.geo.GeoJson.MAX_GEOMETRY_VERTICES;
import static io.sapl.functions.geo.GeoJson.MAX_GEO_INPUT_BYTES;
import static io.sapl.functions.geo.GeoJson.MAX_NESTING_DEPTH;
import static io.sapl.functions.geo.GeodesicDistance.ERROR_EMPTY_DISTANCE;
import static io.sapl.functions.geo.GeographicFunctionLibrary.ERROR_DISTANCE_COMPARISON_LIMIT;
import static io.sapl.functions.geo.GeographicFunctionLibrary.ERROR_TOO_MANY_COMPARISONS;
import static io.sapl.functions.geo.GeographicFunctionLibrary.MAX_PAIRWISE_COMPARISONS;
import static io.sapl.functions.geo.GeometryBuffer.ERROR_BUFFER_WIDTH_OUT_OF_RANGE;
import static io.sapl.functions.geo.GeometryBuffer.ERROR_BUFFER_WIDTH_TOO_SMALL;
import static io.sapl.functions.geo.GeometryBuffer.ERROR_TOO_MANY_BUFFERED_EDGES;
import static io.sapl.functions.geo.GeometryBuffer.MAX_BUFFERED_EDGES;
import static io.sapl.functions.geo.GeometryBuffer.MAX_CROSSINGS;
import static io.sapl.functions.geo.GeometryBuffer.MAX_EXTENT_IN_WIDTHS;
import static io.sapl.functions.geo.GeometryBuffer.MAX_WIDTH;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_CLOSE_EDGES;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_CROSSINGS;
import static io.sapl.functions.geo.GeometryWork.ERROR_TOO_MANY_OVERLAPS;
import static io.sapl.functions.geo.GeometryWork.MAX_CLOSE_EDGES;
import static io.sapl.functions.geo.GeometryWork.MAX_CROSSING_EDGES;
import static io.sapl.functions.geo.GeometryWork.MAX_OVERLAPS;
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
        val overlaps    = Value.error(ERROR_TOO_MANY_OVERLAPS.formatted(MAX_OVERLAPS));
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
                limit("vertices of a union", TOO_COMPLEX,
                        () -> GeographicFunctionLibrary.union(zigzag(60_000), zigzag(60_000))),
                limit("members of a union", TOO_COMPLEX, () -> GeographicFunctionLibrary.union(tooManyPoints)),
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
                        () -> GeographicFunctionLibrary.intersects(zigzag(90_000), multiPoint(4_000))),
                limit("steps of lines that do not meet", steps,
                        () -> GeographicFunctionLibrary.intersects(copies(800, 0, 0, 1, 1),
                                copies(800, 0.5, 0, 1, 0.4))),
                limit("steps of lines that are not equal", steps,
                        () -> GeographicFunctionLibrary.atLeastOneMemberOf(copies(800, 0, 0, 1, 1),
                                copies(800, 0, 1, 1, 0))),
                limit("steps of a line that crosses itself", steps,
                        () -> GeographicFunctionLibrary.crosses(crossing(800), crossing(100))),
                limit("steps of lines that cross", steps,
                        () -> GeographicFunctionLibrary.intersects(slope(2_000), strips(2_000))),
                limit("steps of areas that cross", steps,
                        () -> GeographicFunctionLibrary.overlaps(comb(600, false), comb(600, true))),
                limit("steps of areas with edges above each other", steps,
                        () -> GeographicFunctionLibrary.overlaps(comb(15_000, true), comb(2, false))),
                limit("steps of an area along a line", steps,
                        () -> GeographicFunctionLibrary.covers(zigzag(90_000), along(80_000))),
                limit("steps of points of a collection in an area", steps,
                        () -> GeographicFunctionLibrary.covers(zigzag(90_000),
                                collection(Collections.nCopies(2_300, inside()).toArray(Value[]::new)))),
                limit("steps of areas that touch no edge", steps,
                        () -> GeographicFunctionLibrary.covers(zigzag(85_000), parcels(2_400, 0.2, 10))),
                limit("close edges of an overlay", Value.error(ERROR_TOO_MANY_CLOSE_EDGES.formatted(MAX_CLOSE_EDGES)),
                        () -> GeographicFunctionLibrary.intersection(slope(1_500), comb(2, false))),
                limit("edges that overlap in an overlay", crossings,
                        () -> GeographicFunctionLibrary.intersection(ledge(30_000, 0), ledge(30_000, 0.5))),
                limit("comparisons of a distance",
                        Value.error(ERROR_DISTANCE_COMPARISON_LIMIT.formatted(MAX_PAIRWISE_COMPARISONS)),
                        () -> GeographicFunctionLibrary.distance(line(1_001), line(1_000))),
                limit("edges beside each other in a union", overlaps,
                        () -> GeographicFunctionLibrary.union(strips(6_000), comb(2, false))),
                limit("edges beside each other in a buffer", overlaps,
                        () -> GeographicFunctionLibrary.buffer(slope(8_000), (NumberValue) json("0.0001"))),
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

    static Stream<Arguments> largeInputs() {
        val line    = insideLine(40_000, 0.2, 20);
        val outside = insideLine(90_000, -0.09, 10);
        return Stream.of(
                arguments("parcels in a district", true,
                        call(() -> GeographicFunctionLibrary.covers(zigzag(1_000), parcels(10_000, 0.2, 10)))),
                arguments("parcels apart from each other", false, call(
                        () -> GeographicFunctionLibrary.intersects(parcels(1_000, 0.2, 10), parcels(1_000, 0.2, 30)))),
                arguments("a track in a detailed area", true,
                        call(() -> GeographicFunctionLibrary.covers(zigzag(60_000), line))),
                arguments("a track in the bounds of an area and outside of it", true,
                        call(() -> GeographicFunctionLibrary.disjoint(zigzag(8_000), outside))),
                arguments("a track that runs to and fro", true,
                        call(() -> GeographicFunctionLibrary.covers(zigzag(1_000), insideLine(90_000, 0.5, 20)))));
    }

    private static Supplier<Value> call(Supplier<Value> call) {
        return call;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("largeInputs")
    @DisplayName("a relation of usual large geometries is answered")
    void whenGeometriesAreLargeThenTheirRelationIsAnswered(String name, boolean expected, Supplier<Value> call) {
        assertThat(call.get()).isEqualTo(Value.of(expected));
    }

    @Test
    @DisplayName("adjacent parcels are joined")
    void whenParcelsAreAdjacentThenTheirUnionIsComputed() {
        val parcels = ((ArrayValue) adjacentParcels(100).get("geometries")).stream().map(ObjectValue.class::cast)
                .toArray(ObjectValue[]::new);
        assertThat(GeographicFunctionLibrary.union(parcels)).isInstanceOf(ObjectValue.class);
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
                .mapToObj(i -> Value.ofArray(Value.of(i % 100 * 0.5), Value.of(Math.floorDiv(i, 100) * 0.05)))
                .toArray(Value[]::new));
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

    private static ObjectValue copies(int count, double fromX, double fromY, double toX, double toY) {
        val copy = geometry("LineString", "coordinates", Value.ofArray(position(fromX, fromY), position(toX, toY)));
        return collection(Collections.nCopies(count, copy).toArray(Value[]::new));
    }

    /**
     * Areas beside each other.
     */
    private static ObjectValue strips(int count) {
        val strips = IntStream.range(0, count).mapToObj(i -> {
            val west = (double) i / count;
            val east = (i + 0.5) / count;
            val ring = Value.ofArray(position(west, -50), position(east, -50), position(east, 50), position(west, 50),
                    position(west, -50));
            return new ArrayValue(new Value[] { ring });
        });
        return geometry("MultiPolygon", "coordinates", Value.ofArray(strips.toArray(Value[]::new)));
    }

    /**
     * Lines beside each other, from west to east a little to the north.
     */
    private static ObjectValue slope(int count) {
        val lines = IntStream.range(0, count).mapToObj(i -> Value
                .ofArray(position(-0.1 + 0.00001 * i, (double) i / count - 1), position(1.1, (double) i / count)));
        return geometry("MultiLineString", "coordinates", Value.ofArray(lines.toArray(Value[]::new)));
    }

    /**
     * An area with long teeth.
     */
    private static ObjectValue comb(int teeth, boolean isEastward) {
        val edge = IntStream.range(0, 3 * teeth)
                .mapToObj(i -> i % 3 == 1 ? at(isEastward, i, teeth, 2) : at(isEastward, i - 0.1 * (i % 3), teeth, 0));
        val rest = Stream.of(at(isEastward, 3.0 * teeth, teeth, -1), at(isEastward, 0, teeth, -1),
                at(isEastward, 0, teeth, 0));
        val ring = Value.ofArray(Stream.concat(edge, rest).toArray(Value[]::new));
        return geometry("Polygon", "coordinates", new ArrayValue(new Value[] { ring }));
    }

    private static Value at(boolean isEastward, double along, int teeth, double across) {
        val ordinate = along / (3 * teeth);
        return isEastward ? position(across, ordinate) : position(ordinate, across);
    }

    /**
     * A line from tooth to tooth of a zigzag.
     */
    private static ObjectValue along(int count) {
        val edge = IntStream.range(0, count).mapToObj(i -> position(i / 90_000.0, 0));
        return geometry("LineString", "coordinates", Value.ofArray(edge.toArray(Value[]::new)));
    }

    private static Value inside() {
        return geometry("Point", "coordinates", position(0.5, 10));
    }

    private static ObjectValue parcel(double west, double south, double size) {
        val ring = Value.ofArray(position(west, south), position(west + size, south),
                position(west + size, south + size), position(west, south + size), position(west, south));
        return geometry("Polygon", "coordinates", new ArrayValue(new Value[] { ring }));
    }

    /**
     * Small areas in rows of 100 that do not meet.
     */
    private static ObjectValue parcels(int count, double west, double south) {
        return collection(IntStream.range(0, count)
                .mapToObj(i -> parcel(west + i % 100 * 0.001, south + Math.floorDiv(i, 100) * 0.001, 0.0005))
                .toArray(Value[]::new));
    }

    private static ObjectValue adjacentParcels(int rows) {
        return collection(IntStream.range(0, rows * rows)
                .mapToObj(i -> parcel(i % rows * 0.5, Math.floorDiv(i, rows) * 0.5, 0.5)).toArray(Value[]::new));
    }

    /**
     * A line that runs to and fro.
     */
    private static ObjectValue insideLine(int count, double west, double south) {
        val positions = IntStream.range(0, count)
                .mapToObj(i -> position(west + i % 2 * 0.01, south + i % 500 * 0.00001));
        return geometry("LineString", "coordinates", Value.ofArray(positions.toArray(Value[]::new)));
    }

    /**
     * An area with many positions on a straight edge.
     */
    private static ObjectValue ledge(int count, double offset) {
        val edge = IntStream.range(0, count).mapToObj(i -> position((i + offset) / count, 0));
        val rest = Stream.of(position(2, 0), position(2, 1), position(offset / count, 0));
        val ring = Value.ofArray(Stream.concat(edge, rest).toArray(Value[]::new));
        return geometry("Polygon", "coordinates", new ArrayValue(new Value[] { ring }));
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
