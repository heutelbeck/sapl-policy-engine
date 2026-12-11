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

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.UndefinedValue;
import io.sapl.api.model.Value;
import io.sapl.attributes.http.BlockingWebClient;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.functions.geo.GeographicFunctionLibrary;
import lombok.SneakyThrows;
import lombok.val;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;

import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_BAD_RESPONSE_EXPECTED_ARRAY;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_INVALID_ENTITY_ID;
import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_REQUIRED_FIELD_MISSING;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Traccar policy information point against a Traccar server")
class TraccarPolicyInformationPointIT {
    private static final JsonMapper                    MAPPER      = JsonMapper.builder().build();
    private static final BlockingWebClient             CLIENT      = new BlockingWebClient(MAPPER,
            HttpClient.newHttpClient());
    private static final TraccarPolicyInformationPoint TRACCAR_PIP = new TraccarPolicyInformationPoint(CLIENT);

    private static TextValue   deviceId;
    private static TextValue   geofenceId1;
    private static TextValue   geofenceId2;
    private static ObjectValue config;
    private static ObjectValue badConfig;
    private static ObjectValue secrets;
    private static ObjectValue tokenSecrets;
    private static String      email;
    private static String      password;
    private static String      host;
    private static int         port;

    @SuppressWarnings("resource")
    private static final GenericContainer<?> traccarContainer = new GenericContainer<>(
            DockerImageName.parse("traccar/traccar:6.7")).withExposedPorts(8082, 5055).withReuse(false)
            .waitingFor(Wait.forHttp("/").forPort(8082).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(2L)));

    private static ObjectValue config(String host, int port) {
        return (ObjectValue) json("""
                {
                    "baseUrl": "http://%s:%d",
                    "allowInsecureTransport": true
                }""".formatted(host, port));
    }

    private static ObjectValue secrets(String email, String password) {
        return ObjectValue.builder().put("traccar",
                ObjectValue.builder().put("username", Value.of(email)).put("password", Value.of(password)).build())
                .build();
    }

    @BeforeAll
    @SneakyThrows
    static void setUp() {
        traccarContainer.start();
        email    = "test@fake.de";
        password = "1234";
        host     = traccarContainer.getHost();
        port     = traccarContainer.getMappedPort(8082);
        val uniqueDeviceId = "12345689";
        val traccarClient  = new TraccarTestClient(host, port, traccarContainer.getMappedPort(5055), email, password);
        traccarClient.registerUser(email, password);
        deviceId = Value.of(traccarClient.createDevice(uniqueDeviceId));
        val geofence1 = """
                {
                 "name":"fence1",
                 "description": "description for fence1",
                 "area":"POLYGON ((51.46488171048915 7.5781140235940825, 51.464847977218824 7.578980375357105, 51.46309381279673 7.579215012292622, 51.4629251395873 7.578835983396743, 51.46488171048915 7.5781140235940825))"
                }
                """;
        geofenceId1 = Value.of(traccarClient.createGeofence(geofence1));

        val geofence2 = """
                {
                 "name":"lmu",
                 "description": "description for lmu",
                 "area":"POLYGON ((48.150402911178844 11.566792870984045, 48.1483205765966 11.56544925428264, 48.147576865197465 11.56800995875841, 48.14969540929175 11.56935357546081, 48.150402911178844 11.566792870984045))"
                }
                """;
        geofenceId2 = Value.of(traccarClient.createGeofence(geofence2));
        traccarClient.addTraccarPosition(uniqueDeviceId, 51.4642414, 7.5789155, 198.8);
        config       = config(host, port);
        badConfig    = config("some-bad-server.invalid", 8082);
        secrets      = secrets(email, password);
        tokenSecrets = ObjectValue.builder()
                .put("traccar", ObjectValue.builder().put("token", Value.of(traccarClient.createToken())).build())
                .build();
    }

    @Nested
    @DisplayName("endpoints without an entity")
    class EndpointsWithoutEntityTests {

        static List<Arguments> serverSettingsVariations() {
            return List.of(arguments("default config", """
                    {
                        "baseUrl": "http://%s:%d",
                        "allowInsecureTransport": true
                    }"""), arguments("base URL with a trailing slash", """
                    {
                        "baseUrl": "http://%s:%d/",
                        "allowInsecureTransport": true
                    }"""));
        }

        static List<Arguments> collectionEndpoints() {
            Function<ObjectValue, Stream<Value>> devices   = cfg -> TRACCAR_PIP.devices(context(cfg, secrets));
            Function<ObjectValue, Stream<Value>> geofences = cfg -> TRACCAR_PIP.geofences(context(cfg, secrets));
            return List.of(arguments("devices", devices), arguments("geofences", geofences));
        }

        static List<Arguments> endpointsWithoutEntity() {
            Function<ObjectValue, Stream<Value>> server    = cfg -> TRACCAR_PIP.server(context(cfg, secrets));
            val                                  endpoints = new ArrayList<>(collectionEndpoints());
            endpoints.addFirst(arguments("server", server));
            return endpoints;
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("returns server info")
        @MethodSource("serverSettingsVariations")
        void whenValidSettingsThenReturnsServerInfo(String description, String settingsTemplate) {
            val testConfig = (ObjectValue) json(settingsTemplate.formatted(host, port));
            try (val stream = TRACCAR_PIP.server(context(testConfig, secrets))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOfSatisfying(ObjectValue.class,
                                server -> assertThat(server.containsKey("mapUrl")).isTrue()));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("collectionEndpoints")
        @DisplayName("returns an array of entities")
        void whenValidSettingsThenReturnsArray(String name, Function<ObjectValue, Stream<Value>> method) {
            try (val stream = method.apply(config)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ArrayValue.class));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("endpointsWithoutEntity")
        @DisplayName("returns error for invalid config")
        void whenInvalidConfigThenReturnsError(String name, Function<ObjectValue, Stream<Value>> method) {
            try (val stream = method.apply(badConfig)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(15))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("endpointsWithoutEntity")
        @DisplayName("returns error for a config without baseUrl")
        void whenEmptyConfigThenReturnsError(String name, Function<ObjectValue, Stream<Value>> method) {
            try (val stream = method.apply(Value.EMPTY_OBJECT)) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_REQUIRED_FIELD_MISSING, "baseUrl")))
                        .awaitsCompletion();
            }
        }
    }

    @Nested
    @DisplayName("single-resource endpoints with deviceId")
    class DeviceResourceTests {

        static List<Arguments> deviceEndpoints() {
            BiFunction<Value, ObjectValue, Stream<Value>> device          = (id, cfg) -> TRACCAR_PIP
                    .device((TextValue) id, context(cfg, secrets));
            BiFunction<Value, ObjectValue, Stream<Value>> traccarPosition = (id, cfg) -> TRACCAR_PIP
                    .traccarPosition((TextValue) id, context(cfg, secrets));
            BiFunction<Value, ObjectValue, Stream<Value>> position        = (id, cfg) -> TRACCAR_PIP
                    .position((TextValue) id, context(cfg, secrets));
            return List.of(arguments("device", device, "name"),
                    arguments("traccarPosition", traccarPosition, TraccarSchemata.LONGITUDE),
                    arguments("position", position, "coordinates"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("deviceEndpoints")
        @DisplayName("returns data for valid device")
        void whenValidDeviceIdThenReturnsData(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(deviceId, config)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(((ObjectValue) v).containsKey(expectedKey)).isTrue());
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("deviceEndpoints")
        @DisplayName("returns error for invalid device")
        void whenInvalidDeviceIdThenReturnsError(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(Value.of("invalid"), config)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_INVALID_ENTITY_ID)));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("deviceEndpoints")
        @DisplayName("returns the error for an entity that is no identifier and no data of another device")
        void whenEntityIsNoIdentifierThenReturnsErrorAndNoDataOfAnotherDevice(String name,
                BiFunction<Value, ObjectValue, Stream<Value>> method, String expectedKey) {
            val values = List.of("", "0", "-1", "-5").stream()
                    .map(entity -> StreamAssertions.assertThat(method.apply(Value.of(entity), config)).drain());

            assertThat(values).containsOnly(List.of(Value.error(ERROR_INVALID_ENTITY_ID)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("deviceEndpoints")
        @DisplayName("returns error for invalid config")
        void whenInvalidConfigThenReturnsError(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(deviceId, badConfig)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(15))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("deviceEndpoints")
        @DisplayName("returns error for empty config")
        void whenEmptyConfigThenReturnsError(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(deviceId, Value.EMPTY_OBJECT)) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_REQUIRED_FIELD_MISSING, "baseUrl")))
                        .awaitsCompletion();
            }
        }
    }

    @Nested
    @DisplayName("single-resource endpoints with geofenceId")
    class GeofenceResourceTests {

        static List<Arguments> geofenceEndpoints() {
            BiFunction<Value, ObjectValue, Stream<Value>> traccarGeofence  = (id, cfg) -> TRACCAR_PIP
                    .traccarGeofence((TextValue) id, context(cfg, secrets));
            BiFunction<Value, ObjectValue, Stream<Value>> geofenceGeometry = (id, cfg) -> TRACCAR_PIP
                    .geofenceGeometry((TextValue) id, context(cfg, secrets));
            return List.of(arguments("traccarGeofence", traccarGeofence, TraccarSchemata.AREA),
                    arguments("geofenceGeometry", geofenceGeometry, "coordinates"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("geofenceEndpoints")
        @DisplayName("returns data for valid geofence")
        void whenValidGeofenceIdThenReturnsData(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(geofenceId1, config)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(((ObjectValue) v).containsKey(expectedKey)).isTrue());
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("geofenceEndpoints")
        @DisplayName("returns error for invalid geofence")
        void whenInvalidGeofenceIdThenReturnsError(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(Value.of("invalid"), config)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_INVALID_ENTITY_ID)));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("geofenceEndpoints")
        @DisplayName("returns the error for an entity that is no identifier and no data of another geofence")
        void whenEntityIsNoIdentifierThenReturnsErrorAndNoDataOfAnotherGeofence(String name,
                BiFunction<Value, ObjectValue, Stream<Value>> method, String expectedKey) {
            val values = List.of("", "0", "-1", "-5").stream()
                    .map(entity -> StreamAssertions.assertThat(method.apply(Value.of(entity), config)).drain());

            assertThat(values).containsOnly(List.of(Value.error(ERROR_INVALID_ENTITY_ID)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("geofenceEndpoints")
        @DisplayName("returns error for invalid config")
        void whenInvalidConfigThenReturnsError(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(geofenceId1, badConfig)) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(15))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            }
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("geofenceEndpoints")
        @DisplayName("returns error for empty config")
        void whenEmptyConfigThenReturnsError(String name, BiFunction<Value, ObjectValue, Stream<Value>> method,
                String expectedKey) {
            try (val stream = method.apply(geofenceId1, Value.EMPTY_OBJECT)) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_REQUIRED_FIELD_MISSING, "baseUrl")))
                        .awaitsCompletion();
            }
        }
    }

    @Nested
    @DisplayName("token authentication")
    class TokenAuthenticationTests {

        static List<Arguments> attributesThatNeedCredentials() {
            Function<AttributeAccessContext, Stream<Value>> devices         = TRACCAR_PIP::devices;
            Function<AttributeAccessContext, Stream<Value>> geofences       = TRACCAR_PIP::geofences;
            Function<AttributeAccessContext, Stream<Value>> device          = ctx -> TRACCAR_PIP.device(deviceId, ctx);
            Function<AttributeAccessContext, Stream<Value>> traccarGeofence = ctx -> TRACCAR_PIP
                    .traccarGeofence(geofenceId1, ctx);
            Function<AttributeAccessContext, Stream<Value>> traccarPosition = ctx -> TRACCAR_PIP
                    .traccarPosition(deviceId, ctx);
            return List.of(arguments("devices", devices), arguments("geofences", geofences),
                    arguments("device", device), arguments("traccarGeofence", traccarGeofence),
                    arguments("traccarPosition", traccarPosition));
        }

        @ParameterizedTest(name = "{0}")
        @DisplayName("a token authenticates")
        @MethodSource("attributesThatNeedCredentials")
        void whenTokenInSecretsThenAttributeIsReadFromServer(String name,
                Function<AttributeAccessContext, Stream<Value>> attribute) {
            try (val stream = attribute.apply(context(config, tokenSecrets))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5)).awaitsNext(
                        v -> assertThat(v).isNotInstanceOf(ErrorValue.class).isNotInstanceOf(UndefinedValue.class));
            }
        }

        @Test
        @DisplayName("a token the server does not know does not authenticate")
        void whenTokenIsNotOfServerThenAttributeIsError() {
            val unknownToken = ObjectValue.builder()
                    .put("traccar", ObjectValue.builder().put("token", Value.of("wrong")).build()).build();
            try (val stream = TRACCAR_PIP.devices(context(config, unknownToken))) {
                StreamAssertions.assertThat(stream).withinTimeout(Duration.ofSeconds(5))
                        .awaitsNext(v -> assertThat(v).isInstanceOf(ErrorValue.class));
            }
        }
    }

    @Nested
    @DisplayName("geographic containment")
    class ContainmentTests {

        static List<Arguments> geofencesAndContainment() {
            return List.of(arguments("position inside geofence returns true", geofenceId1, Value.TRUE),
                    arguments("position outside geofence returns false", geofenceId2, Value.FALSE));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("geofencesAndContainment")
        @DisplayName("tells whether the position of the device lies in a geofence")
        void whenPositionAndFenceReadThenContainsTellsContainment(String description, TextValue geofenceId,
                Value expected) throws InterruptedException {
            Value position;
            try (val s = TRACCAR_PIP.position(deviceId, context(config, secrets))) {
                position = s.awaitNext();
            }
            Value fence;
            try (val s = TRACCAR_PIP.geofenceGeometry(geofenceId, context(config, secrets))) {
                fence = s.awaitNext();
            }
            assertThat(List.of(position, fence)).allSatisfy(v -> assertThat(v).isInstanceOf(ObjectValue.class));
            val result = GeographicFunctionLibrary.contains((ObjectValue) fence, (ObjectValue) position);
            assertThat(result).isEqualTo(expected);
        }
    }

    @Nested
    @DisplayName("edge cases")
    class EdgeCaseTests {

        @Mock
        private BlockingWebClient mockWebClient;

        @Test
        @DisplayName("traccarPosition returns error for empty array response")
        void whenEmptyArrayResponseThenReturnsError() {
            when(mockWebClient.httpRequest(any(), any())).thenAnswer(invocation -> Streams.just(json("[]")));
            val testPip      = new TraccarPolicyInformationPoint(mockWebClient);
            val testConfig   = (ObjectValue) json("""
                    {
                        "baseUrl": "http://test.de:8082",
                        "allowInsecureTransport": true
                    }
                    """);
            val testSecrets  = secrets("email@address.org", "password");
            val someDeviceId = Value.of("1");

            try (val stream = testPip.traccarPosition(someDeviceId, context(testConfig, testSecrets))) {
                StreamAssertions.assertThat(stream)
                        .awaitsNext(v -> assertThat(v).isEqualTo(Value.error(ERROR_BAD_RESPONSE_EXPECTED_ARRAY)));
            }
        }
    }
}
