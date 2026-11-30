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
package io.sapl.pip.geo.traccar;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Streams;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.functions.libraries.SchemaValidationLibrary;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Arrays;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar policy information point")
class TraccarPolicyInformationPointTests {

    private static final ObjectValue BASE_CONFIG = (ObjectValue) json("""
            {
                "baseUrl": "http://localhost:8082",
                "allowInsecureHttp": true
            }
            """);

    @Mock
    private BlockingWebClient mockWebClient;

    private static ObjectValue secretsWithToken(String token) {
        return ObjectValue.builder().put("traccar", ObjectValue.builder().put("token", Value.of(token)).build())
                .build();
    }

    @Test
    @DisplayName("when the position request fails upstream then the original error is propagated unchanged")
    void whenPositionRequestFailsUpstreamThenOriginalErrorIsPropagated() {
        val upstreamError = Value.error("Connection refused: Traccar server unreachable.");
        when(mockWebClient.httpRequest(any(), any())).thenReturn(Streams.just(upstreamError));
        val pip     = new TraccarPolicyInformationPoint(mockWebClient);
        val secrets = secretsWithToken("my-api-token");

        try (val stream = pip.traccarPosition((TextValue) Value.of("12345"), BASE_CONFIG, secrets)) {
            StreamAssertions.assertThat(stream).awaitsNext(value -> assertThat(value).isEqualTo(upstreamError));
        }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "CIRCLE (51.36 7.48, 100)", "POINT (51 7)", "LINESTRING (51 7, 52 8)", "LINESTRING EMPTY",
            "POLYGON ((51 7, 51 8, 52 8, 51 7))", "POLYGON EMPTY", "MULTIPOINT ((51 7), (52 8))",
            "MULTILINESTRING ((51 7, 52 8))", "MULTIPOLYGON (((51 7, 51 8, 52 8, 51 7)))",
            "GEOMETRYCOLLECTION (POINT (51 7), GEOMETRYCOLLECTION (LINESTRING (51 7, 52 8)))",
            "GEOMETRYCOLLECTION EMPTY" })
    @DisplayName("the geometry of a geofence complies with the schemas of its attributes")
    void whenGeofenceIsReadThenItsGeometryCompliesWithTheSchemas(String area) {
        val geofence = ObjectValue.builder().put("area", Value.of(area)).build();
        when(mockWebClient.httpRequest(any(), any())).thenReturn(Streams.just(geofence));
        val pip     = new TraccarPolicyInformationPoint(mockWebClient);
        val secrets = secretsWithToken("my-api-token");
        val schemas = Arrays.stream(TraccarPolicyInformationPoint.class.getDeclaredMethods())
                .filter(method -> "geofenceGeometry".equals(method.getName()))
                .filter(method -> method.isAnnotationPresent(Attribute.class))
                .map(method -> (ObjectValue) json(method.getAnnotation(Attribute.class).schema())).toList();

        try (val stream = pip.geofenceGeometry((TextValue) Value.of("1"), BASE_CONFIG, secrets)) {
            StreamAssertions.assertThat(stream).awaitsNext(geometry -> assertThat(schemas).hasSize(2).allSatisfy(
                    schema -> assertThat(SchemaValidationLibrary.isCompliant(geometry, schema)).isEqualTo(Value.TRUE)));
        }
    }

    @Test
    @DisplayName("what is no geometry does not comply with the schema of the geometry of a geofence")
    void whenValueIsNoGeometryThenItDoesNotComplyWithTheSchema() {
        val schema  = (ObjectValue) json(TraccarSchemata.GEOFENCE_GEOMETRY_SCHEMA);
        val feature = json("""
                { "type": "Feature", "geometry": null, "properties": {} }
                """);
        assertThat(SchemaValidationLibrary.isCompliant(feature, schema)).isEqualTo(Value.FALSE);
    }
}
