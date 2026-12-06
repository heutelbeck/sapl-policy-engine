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
package io.sapl.functions.geo.traccar;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.functions.geo.GeographicFunctionLibrary;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Collections;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.traccar.TraccarFunctionLibrary.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("TraccarFunctionLibrary")
class TraccarFunctionLibraryTests {

    private static final int EXCESSIVE_WKT_NESTING_DEPTH = 130;

    static Stream<Arguments> traccarPositionConversionCases() {
        return Stream.of(arguments("with altitude", """
                { "latitude": 37.7749, "longitude": -122.4194, "altitude": 100.0 }
                """, """
                {"type":"Point","coordinates":[-122.4194,37.7749,100]}
                """), arguments("without altitude", """
                { "latitude": 37.7749, "longitude": -122.4194 }
                """, """
                {"type":"Point","coordinates":[-122.4194,37.7749]}
                """), arguments("with an altitude that is no number", """
                { "latitude": 37.7749, "longitude": -122.4194, "altitude": "not-a-number" }
                """, """
                {"type":"Point","coordinates":[-122.4194,37.7749]}
                """));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("traccarPositionConversionCases")
    @DisplayName("a Traccar position becomes a GeoJSON point")
    void whenTraccarPositionConvertedThenReturnsExpectedGeoJson(String description, String positionJson,
            String expectedJson) {
        val position = (ObjectValue) json(positionJson);
        val expected = json(expectedJson);
        assertThat(traccarPositionToGeoJSON(position)).isEqualTo(expected);
    }

    static Stream<Arguments> incompletePositionCases() {
        return Stream.of(arguments("no longitude", "{}", ERROR_NO_VALID_LONGITUDE_FIELD), arguments("no latitude", """
                {
                    "longitude": 12.12
                }
                """, ERROR_NO_VALID_LATITUDE_FIELD));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("incompletePositionCases")
    @DisplayName("a Traccar position without a valid coordinate is an error")
    void whenTraccarPositionMissesCoordinateThenReturnsError(String description, String positionJson,
            String expectedError) {
        val position = (ObjectValue) json(positionJson);
        assertThat(traccarPositionToGeoJSON(position)).isEqualTo(Value.error(expectedError));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { """
            { "latitude": 91, "longitude": 1 }""", """
            { "latitude": 1, "longitude": -180.1 }""" })
    @DisplayName("a Traccar position out of range is an error")
    void whenTraccarPositionIsOutOfRangeThenReturnsError(String positionJson) {
        val position = (ObjectValue) json(positionJson);
        assertThat(traccarPositionToGeoJSON(position)).isEqualTo(Value.error(ERROR_POSITION_OUT_OF_RANGE));
    }

    @Test
    @DisplayName("a Traccar object with a field that is no JSON value is an error")
    void whenTraccarFieldIsNoJsonThenReturnsError() {
        val position = ObjectValue.builder().put("latitude", Value.of(1)).put("longitude", Value.of(2))
                .put("area", Value.of("POINT (1 2)")).put("speed", Value.error("Sensor failed.")).build();
        assertThat(new Value[] { traccarPositionToGeoJSON(position), traccarGeofenceToGeoJson(position) })
                .containsOnly(Value.error(ERROR_NOT_JSON));
    }

    @Test
    @DisplayName("a Traccar geofence with a valid polygon becomes a GeoJSON polygon")
    void whenTraccarGeofenceHasValidPolygonThenReturnsGeoJsonPolygon() {
        val geofence = (ObjectValue) json("""
                {
                  "area" : "POLYGON ((30 10, 40 40, 20 40, 10 20, 30 10))"
                }
                """);
        val expected = json("""
                {
                    "type":"Polygon",
                    "coordinates":[[[10,30],[40,40],[40,20],[20,10],[10,30]]]
                }
                """);
        assertThat(traccarGeofenceToGeoJson(geofence)).isEqualTo(expected);
    }

    @Test
    @DisplayName("a Traccar circle becomes a polygon with the radius in meters")
    void whenTraccarGeofenceIsACircleThenReturnsPolygonWithTheRadiusInMeters() {
        val circle  = (ObjectValue) traccarGeofenceToGeoJson((ObjectValue) json("""
                { "area": "CIRCLE (51.36 7.48, 500)" }
                """));
        val inside  = (ObjectValue) json("""
                { "type": "Point", "coordinates": [7.4871, 51.36] }
                """);
        val outside = (ObjectValue) json("""
                { "type": "Point", "coordinates": [7.4873, 51.36] }
                """);
        assertThat(new Value[] { GeographicFunctionLibrary.covers(circle, inside),
                GeographicFunctionLibrary.covers(circle, outside) }).containsExactly(Value.TRUE, Value.FALSE);
    }

    @Test
    @DisplayName("a malformed Traccar circle is an error")
    void whenTraccarCircleIsMalformedThenReturnsError() {
        val circle = (ObjectValue) json("""
                { "area": "CIRCLE (51 7)" }
                """);
        assertThat(traccarGeofenceToGeoJson(circle))
                .isEqualTo(Value.error(ERROR_GEOMETRY_PROCESSING.formatted(ERROR_INVALID_CIRCLE)));
    }

    @Test
    @DisplayName("a Traccar geofence that is no line has no distance")
    void whenTraccarGeofenceIsNoLineThenItHasNoDistance() {
        val area = (ObjectValue) json("""
                { "area": "POINT (51 7)" }
                """);
        assertThat(traccarGeofenceDistance(area)).isEqualTo(Value.error(ERROR_NO_LINE));
    }

    @Test
    @DisplayName("a Traccar geofence distance that is no number is an error")
    void whenTraccarGeofenceDistanceIsNoNumberThenReturnsError() {
        val route = (ObjectValue) json("""
                { "area": "LINESTRING (51 7, 52 7)", "attributes": { "polylineDistance": "far" } }
                """);
        assertThat(traccarGeofenceDistance(route)).isEqualTo(Value.error(ERROR_INVALID_DISTANCE));
    }

    static Stream<Arguments> invalidAreaCases() {
        return Stream.of(arguments("invalid WKT", "invalid WKT"),
                arguments("degenerate polygon", "POLYGON ((30 10, 40 40))"),
                arguments("WKT exceeding the input limit", "POINT (1 1)".repeat(420_000)),
                arguments("WKT nested too deep", nestedGeometryCollection(EXCESSIVE_WKT_NESTING_DEPTH)),
                arguments("WKT with too many geometries", multiPointOf(50_001)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidAreaCases")
    @DisplayName("a Traccar geofence with an area that is no valid geometry is an error")
    void whenTraccarGeofenceAreaIsInvalidThenReturnsError(String description, String area) {
        val geofence = (ObjectValue) json("""
                {
                  "area" : "%s"
                }
                """.formatted(area));
        assertThat(traccarGeofenceToGeoJson(geofence)).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { """
            { "area" : 12345 }""", """
            { "invalid" : "data" }""" })
    @DisplayName("a Traccar geofence without a textual area is an error")
    void whenTraccarGeofenceAreaIsNotTextOrMissingThenReturnsError(String geofenceJson) {
        val geofence = (ObjectValue) json(geofenceJson);
        assertThat(traccarGeofenceToGeoJson(geofence)).isEqualTo(Value.error(ERROR_GEOFENCE_MISSING_AREA));
    }

    private static String multiPointOf(int points) {
        return "MULTIPOINT (" + String.join(", ", Collections.nCopies(points, "(1 1)")) + ")";
    }

    private static String nestedGeometryCollection(int depth) {
        val builder = new StringBuilder();
        for (int i = 0; i < depth; i++) {
            builder.append("GEOMETRYCOLLECTION(");
        }
        builder.append("POINT (1 1)");
        builder.append(")".repeat(depth));
        return builder.toString();
    }
}
