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
import io.sapl.api.model.Value;
import io.sapl.api.stream.Streams;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.functions.libraries.SchemaValidationLibrary;
import io.sapl.schema.Schema;
import io.sapl.schema.SchemaLimits;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar policy information point")
class TraccarPolicyInformationPointTests {

    private static final ObjectValue BASE_CONFIG = (ObjectValue) json("""
            {
                "baseUrl": "http://localhost:8082",
                "allowInsecureTransport": true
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

        try (val stream = pip.traccarPosition(Value.of("12345"), context(BASE_CONFIG, secrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(value -> assertThat(value).isEqualTo(upstreamError));
        }
    }

    static Stream<String> attributesWithSchemas() {
        return Arrays.stream(TraccarPolicyInformationPoint.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(Attribute.class))
                .filter(method -> !method.getAnnotation(Attribute.class).schema().isBlank()).map(Method::getName)
                .distinct();
    }

    private static List<Value> schemasOfAttribute(String attribute) {
        return Arrays.stream(TraccarPolicyInformationPoint.class.getDeclaredMethods())
                .filter(method -> method.getName().equals(attribute) && method.isAnnotationPresent(Attribute.class))
                .map(method -> json(method.getAnnotation(Attribute.class).schema())).toList();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("attributesWithSchemas")
    @DisplayName("the schema of every attribute is a schema of the SAPL profile, so editors propose its paths and policies can check against it")
    void whenAttributeHasSchemaThenItIsSchemaOfTheProfile(String attribute) {
        assertThat(schemasOfAttribute(attribute))
                .allSatisfy(schema -> assertThatCode(() -> Schema.compile(schema, Map.of(), SchemaLimits.defaults()))
                        .doesNotThrowAnyException());
    }

    @ParameterizedTest(name = "{0}")
    @DisplayName("the geometry of a geofence complies with the schemas of its attributes")
    @ValueSource(strings = { "CIRCLE (51.36 7.48, 100)", "POINT (51 7)", "LINESTRING (51 7, 52 8)", "LINESTRING EMPTY",
            "POLYGON ((51 7, 51 8, 52 8, 51 7))", "POLYGON EMPTY", "MULTIPOINT ((51 7), (52 8))",
            "MULTILINESTRING ((51 7, 52 8))", "MULTIPOLYGON (((51 7, 51 8, 52 8, 51 7)))",
            "GEOMETRYCOLLECTION (POINT (51 7), GEOMETRYCOLLECTION (LINESTRING (51 7, 52 8)))",
            "GEOMETRYCOLLECTION EMPTY" })
    void whenGeofenceIsReadThenItsGeometryCompliesWithTheSchemas(String area) {
        val geofence = ObjectValue.builder().put("area", Value.of(area)).build();
        when(mockWebClient.httpRequest(any(), any())).thenReturn(Streams.just(geofence));
        val pip     = new TraccarPolicyInformationPoint(mockWebClient);
        val secrets = secretsWithToken("my-api-token");
        val schemas = schemasOfAttribute("geofenceGeometry");

        try (val stream = pip.geofenceGeometry(Value.of("1"), context(BASE_CONFIG, secrets))) {
            StreamAssertions.assertThat(stream).awaitsNext(geometry -> assertThat(schemas).hasSize(2).allSatisfy(
                    schema -> assertThat(SchemaValidationLibrary.isCompliant(geometry, schema)).isEqualTo(Value.TRUE)));
        }
    }

    static List<Arguments> answersOfTraccarWithMembersThatAreNull() {
        return List.of(arguments("server", TraccarSchemata.SERVER_SCHEMA, """
                {"id": 1, "attributes": {}, "registration": false, "readonly": false, "deviceReadonly": false,
                 "map": null, "bingKey": null, "mapUrl": null, "overlayUrl": null, "latitude": 0.0, "longitude": 0.0,
                 "zoom": 0, "forceSettings": false, "coordinateFormat": null, "limitCommands": false,
                 "poiLayer": null, "announcement": null, "openIdEnabled": false, "openIdForce": false,
                 "version": "6.7.3"}""", Value.TRUE), arguments("device", TraccarSchemata.DEVICE_SCHEMA, """
                {"id": 2, "attributes": {}, "groupId": 0, "calendarId": 0, "name": "Silent Device", "uniqueId": "222",
                 "status": "offline", "lastUpdate": null, "positionId": 0, "phone": null, "model": null,
                 "contact": null, "category": null, "disabled": false, "expirationTime": null}""", Value.TRUE),
                arguments("devices", TraccarSchemata.DEVICES_SCHEMA, """
                        [{"id": 2, "attributes": {}, "groupId": 0, "calendarId": 0, "name": "Silent Device",
                          "uniqueId": "222", "status": "offline", "lastUpdate": null, "positionId": 0, "phone": null,
                          "model": null, "contact": null, "category": null, "disabled": false,
                          "expirationTime": null}]""", Value.TRUE),
                arguments("position", TraccarSchemata.POSITION_SCHEMA, """
                        {"id": 1, "attributes": {"distance": 0.0, "totalDistance": 0.0, "motion": false},
                         "deviceId": 1, "protocol": "osmand", "serverTime": "2026-12-10T20:41:09.465+00:00",
                         "deviceTime": "2023-07-09T13:34:19.000+00:00", "fixTime": "2023-07-09T13:34:19.000+00:00",
                         "outdated": false, "valid": true, "latitude": 51.4642414, "longitude": 7.5789155,
                         "altitude": 198.8, "speed": 0.0, "course": 0.0, "address": null, "accuracy": 14.0,
                         "network": null, "geofenceIds": null}""", Value.TRUE));
    }

    static List<Arguments> membersOfAnotherType() {
        return List.of(arguments("the map of a server", TraccarSchemata.SERVER_SCHEMA, """
                {"map": 5}""", Value.FALSE), arguments("the phone of a device", TraccarSchemata.DEVICE_SCHEMA, """
                {"phone": 5}""", Value.FALSE),
                arguments("the phone of a device among devices", TraccarSchemata.DEVICES_SCHEMA, """
                        [{"phone": 5}]""", Value.FALSE),
                arguments("the geofences of a position", TraccarSchemata.POSITION_SCHEMA, """
                        {"geofenceIds": ["1"]}""", Value.FALSE));
    }

    @ParameterizedTest(name = "{0} complies: {3}")
    @MethodSource({ "answersOfTraccarWithMembersThatAreNull", "membersOfAnotherType" })
    @DisplayName("an answer complies with the schema of its attribute when a member that may be null is null, and not when it has another type")
    void whenMemberThatMayBeNullIsNullOrOfAnotherTypeThenItsComplianceWithTheSchemaFollows(String name, String schema,
            String answer, Value expected) {
        assertThat(SchemaValidationLibrary.isCompliant(json(answer), (ObjectValue) json(schema))).isEqualTo(expected);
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
