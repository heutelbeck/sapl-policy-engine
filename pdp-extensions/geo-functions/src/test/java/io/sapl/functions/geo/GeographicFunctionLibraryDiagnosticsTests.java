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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.Point;
import org.locationtech.jts.io.geojson.GeoJsonWriter;

import java.util.stream.IntStream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.GeographicFunctionLibrary.ERROR_EMPTY_DISTANCE;
import static io.sapl.functions.geo.GeographicFunctionLibrary.ERROR_GEOMETRY_TOO_COMPLEX;
import static io.sapl.functions.geo.GeographicFunctionLibrary.ERROR_TOO_MANY_COMPARISONS;
import static io.sapl.functions.geo.GeographicFunctionLibrary.MAX_GEOMETRY_COUNT;
import static io.sapl.functions.geo.GeographicFunctionLibrary.MAX_GEOMETRY_VERTICES;
import static io.sapl.functions.geo.GeographicFunctionLibrary.MAX_PAIRWISE_COMPARISONS;
import static io.sapl.functions.geo.GeographicFunctionLibrary.distance;
import static io.sapl.functions.geo.GeographicFunctionLibrary.isWithinDistance;
import static io.sapl.functions.geo.GeographicFunctionLibrary.length;
import static io.sapl.functions.geo.GeographicFunctionLibrary.subset;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Geographic diagnostics")
class GeographicFunctionLibraryDiagnosticsTests {

    private static final GeometryFactory GEO_FACTORY = new GeometryFactory();
    private static final ObjectValue     POINT       = (ObjectValue) json("""
            { "type": "Point", "coordinates": [1, 2] }""");

    @ParameterizedTest(name = "{0}")
    @DisplayName("the distance to an empty geometry is an error and never within any distance")
    @ValueSource(strings = { """
            { "type": "GeometryCollection", "geometries": [] }""", """
            { "type": "LineString", "coordinates": [] }""", """
            { "type": "Polygon", "coordinates": [] }""" })
    void whenGeometryIsEmptyThenDistancesAreErrors(String emptyGeometry) {
        val empty    = (ObjectValue) json(emptyGeometry);
        val expected = Value.error(ERROR_EMPTY_DISTANCE);
        assertThat(new Value[] { isWithinDistance(empty, POINT, Value.of(5)),
                isWithinDistance(POINT, empty, Value.of(5)), distance(empty, POINT), distance(POINT, empty) })
                .containsOnly(expected);
    }

    @Test
    @DisplayName("a geometry with too many vertices names the exceeded limit")
    void whenGeometryExceedsVertexLimitThenErrorNamesTheLimit() {
        val coordinates = IntStream.rangeClosed(0, MAX_GEOMETRY_VERTICES).mapToObj(i -> new Coordinate(i, 0))
                .toArray(Coordinate[]::new);
        val line        = geoJson(GEO_FACTORY.createLineString(coordinates));
        assertThat(length(line)).isEqualTo(
                Value.error(ERROR_GEOMETRY_TOO_COMPLEX.formatted(MAX_GEOMETRY_VERTICES, MAX_GEOMETRY_COUNT)));
    }

    @Test
    @DisplayName("a collection comparison with too many pairs names the exceeded limit")
    void whenCollectionComparisonExceedsPairLimitThenErrorNamesTheLimit() {
        val collection = geoJson(GEO_FACTORY.createGeometryCollection(IntStream.rangeClosed(0, 1000)
                .mapToObj(i -> GEO_FACTORY.createPoint(new Coordinate(i, 0))).toArray(Point[]::new)));
        assertThat(subset(collection, collection))
                .isEqualTo(Value.error(ERROR_TOO_MANY_COMPARISONS.formatted(MAX_PAIRWISE_COMPARISONS)));
    }

    private static ObjectValue geoJson(Geometry geometry) {
        return (ObjectValue) json(new GeoJsonWriter().write(geometry));
    }
}
