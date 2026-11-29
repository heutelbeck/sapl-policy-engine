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

import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.functions.geo.traccar.TraccarFunctionLibrary.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("TraccarFunctionLibrary")
class TraccarFunctionLibraryTests {

    private static final int EXCESSIVE_WKT_NESTING_DEPTH = 130;

    static Stream<Arguments> traccarPositionConversionCases() {
        return Stream.of(arguments("""
                { "latitude": 37.7749, "longitude": -122.4194, "altitude": 100.0 }
                """, """
                {"type":"Point","coordinates":[-122.4194,37.7749,100]}
                """), arguments("""
                { "latitude": 37.7749, "longitude": -122.4194 }
                """, """
                {"type":"Point","coordinates":[-122.4194,37.7749]}
                """), arguments("""
                { "latitude": 37.7749, "longitude": -122.4194, "altitude": "not-a-number" }
                """, """
                {"type":"Point","coordinates":[-122.4194,37.7749]}
                """));
    }

    @ParameterizedTest
    @MethodSource("traccarPositionConversionCases")
    void whenTraccarPositionConvertedThenReturnsExpectedGeoJson(String positionJson, String expectedJson) {
        val position = (ObjectValue) json(positionJson);
        val expected = json(expectedJson);
        assertThat(traccarPositionToGeoJSON(position)).isEqualTo(expected);
    }

    @Test
    void whenTraccarPositionMissesLongitudeThenReturnsError() {
        val noLong = (ObjectValue) json("{}");
        val result = traccarPositionToGeoJSON(noLong);
        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) result).message()).contains(ERROR_NO_VALID_LONGITUDE_FIELD);
    }

    @Test
    void whenTraccarPositionMissesLatitudeThenReturnsError() {
        val noLat  = (ObjectValue) json("""
                {
                    "longitude": 12.12
                }
                """);
        val result = traccarPositionToGeoJSON(noLat);
        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) result).message()).contains(ERROR_NO_VALID_LATITUDE_FIELD);
    }

    @ParameterizedTest
    @ValueSource(strings = { """
            { "latitude": 91, "longitude": 1 }""", """
            { "latitude": 1, "longitude": -180.1 }""" })
    void whenTraccarPositionIsOutOfRangeThenReturnsError(String positionJson) {
        val position = (ObjectValue) json(positionJson);
        assertThat(traccarPositionToGeoJSON(position)).isEqualTo(Value.error(ERROR_POSITION_OUT_OF_RANGE));
    }

    @Test
    void whenTraccarFieldIsNoJsonThenReturnsError() {
        val position = ObjectValue.builder().put("latitude", Value.of(1)).put("longitude", Value.of(2))
                .put("area", Value.of("POINT (1 2)")).put("speed", Value.error("Sensor failed.")).build();
        assertThat(new Value[] { traccarPositionToGeoJSON(position), traccarGeofenceToGeoJson(position) })
                .containsOnly(Value.error(ERROR_NOT_JSON));
    }

    @Test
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
        assertThat(GeographicFunctionLibrary.covers(circle, inside)).isEqualTo(Value.TRUE);
        assertThat(GeographicFunctionLibrary.covers(circle, outside)).isEqualTo(Value.FALSE);
    }

    @Test
    void whenTraccarCircleIsMalformedThenReturnsError() {
        val circle = (ObjectValue) json("""
                { "area": "CIRCLE (51 7)" }
                """);
        assertThat(traccarGeofenceToGeoJson(circle))
                .isEqualTo(Value.error(ERROR_GEOMETRY_PROCESSING.formatted(ERROR_INVALID_CIRCLE)));
    }

    @Test
    void whenTraccarGeofenceIsNoLineThenItHasNoDistance() {
        val area = (ObjectValue) json("""
                { "area": "POINT (51 7)" }
                """);
        assertThat(traccarGeofenceDistance(area)).isEqualTo(Value.error(ERROR_NO_LINE));
    }

    @Test
    void whenTraccarGeofenceDistanceIsNoNumberThenReturnsError() {
        val route = (ObjectValue) json("""
                { "area": "LINESTRING (51 7, 52 7)", "attributes": { "polylineDistance": "far" } }
                """);
        assertThat(traccarGeofenceDistance(route)).isEqualTo(Value.error(ERROR_INVALID_DISTANCE));
    }

    @Test
    void whenTraccarGeofenceWktIsInvalidThenReturnsError() {
        val geofence = (ObjectValue) json("""
                {
                  "area" : "invalid WKT"
                }
                """);
        val result   = traccarGeofenceToGeoJson(geofence);
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenTraccarGeofencePolygonIsDegenerateThenReturnsError() {
        val geofence = (ObjectValue) json("""
                {
                  "area" : "POLYGON ((30 10, 40 40, 20 40))"
                }
                """);
        val result   = traccarGeofenceToGeoJson(geofence);
        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenTraccarGeofenceAreaIsNotTextThenReturnsError() {
        val geofence = (ObjectValue) json("""
                {
                  "area" : 12345
                }
                """);
        val result   = traccarGeofenceToGeoJson(geofence);
        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) result).message()).contains(ERROR_GEOFENCE_MISSING_AREA);
    }

    @Test
    void whenTraccarGeofenceAreaIsMissingThenReturnsError() {
        val geofence = (ObjectValue) json("""
                {
                  "invalid" : "data"
                }
                """);
        val result   = traccarGeofenceToGeoJson(geofence);
        assertThat(result).isInstanceOf(ErrorValue.class);
        assertThat(((ErrorValue) result).message()).contains(ERROR_GEOFENCE_MISSING_AREA);
    }

    @Test
    void whenTraccarGeofenceWktExceedsInputLimitThenReturnsError() {
        val geofence = (ObjectValue) json("""
                {
                  "area" : "%s"
                }
                """.formatted("POINT (1 1)".repeat(420_000)));
        val result   = traccarGeofenceToGeoJson(geofence);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenTraccarGeofenceWktNestingExceedsMaximumThenReturnsError() {
        val geofence = (ObjectValue) json("""
                {
                  "area" : "%s"
                }
                """.formatted(nestedGeometryCollection(EXCESSIVE_WKT_NESTING_DEPTH)));
        val result   = traccarGeofenceToGeoJson(geofence);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void whenTraccarGeofenceWktHasTooManyGeometriesThenReturnsError() {
        val builder = new StringBuilder("MULTIPOINT (");
        for (int i = 0; i < 50_001; i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append("(1 1)");
        }
        builder.append(')');
        val geofence = (ObjectValue) json("""
                {
                  "area" : "%s"
                }
                """.formatted(builder));
        val result   = traccarGeofenceToGeoJson(geofence);

        assertThat(result).isInstanceOf(ErrorValue.class);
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
