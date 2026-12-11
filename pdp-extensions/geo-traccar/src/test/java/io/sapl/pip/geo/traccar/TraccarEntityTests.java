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
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.attributes.http.BlockingWebClient;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static io.sapl.pip.geo.traccar.TraccarPolicyInformationPoint.ERROR_INVALID_ENTITY_ID;
import static io.sapl.pip.geo.traccar.TraccarRequestRecorder.request;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.context;
import static io.sapl.pip.geo.traccar.TraccarTestContexts.contextWithoutTraccarConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * The entity of an attribute is the identifier of a device or of a geofence.
 * A policy takes it from the authorization subscription, so it is whatever a
 * subject claims.
 */
@DisplayName("Traccar entities")
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TraccarEntityTests {

    private static final String    SECRETS        = """
            {"traccar":{"username":"u","password":"p"}}""";
    private static final String    AUTHORIZATION  = "Basic dTpw";
    private static final TextValue DEFAULT_SERVER = Value.of("default");

    // Traccar answers a request without an identifier with all devices, all
    // geofences or the positions of all devices.
    private static final String ANSWER_FOR_ALL = """
            [{"id":1,"latitude":1,"longitude":2,"area":"POINT (1 2)"}]""";

    @FunctionalInterface
    private interface EntityAttribute {
        Stream<Value> of(TraccarPolicyInformationPoint pip, TextValue entity, AttributeAccessContext ctx);
    }

    private static final List<EntityAttribute> ENTITY_ATTRIBUTES = List.of(TraccarPolicyInformationPoint::device,
            (pip, entity, ctx) -> pip.device(entity, ctx, DEFAULT_SERVER),
            TraccarPolicyInformationPoint::traccarGeofence,
            (pip, entity, ctx) -> pip.traccarGeofence(entity, ctx, DEFAULT_SERVER),
            TraccarPolicyInformationPoint::geofenceGeometry,
            (pip, entity, ctx) -> pip.geofenceGeometry(entity, ctx, DEFAULT_SERVER),
            TraccarPolicyInformationPoint::traccarPosition,
            (pip, entity, ctx) -> pip.traccarPosition(entity, ctx, DEFAULT_SERVER),
            TraccarPolicyInformationPoint::position, (pip, entity, ctx) -> pip.position(entity, ctx, DEFAULT_SERVER));

    private final TraccarPolicyInformationPoint pip = new TraccarPolicyInformationPoint(
            BlockingWebClient.withDefaults(JsonMapper.builder().build()));

    private TraccarRequestRecorder server;

    @BeforeEach
    void startServer() throws IOException {
        server = new TraccarRequestRecorder(ANSWER_FOR_ALL);
    }

    @AfterEach
    void stopServer() {
        server.close();
    }

    private AttributeAccessContext contextOfServer() {
        return context("""
                {"baseUrl":"%s","allowInsecureTransport":true}""".formatted(server.baseUrl()), SECRETS);
    }

    static List<Arguments> noIdentifiers() {
        return List.of(arguments("an empty text", ""), arguments("zero", "0"), arguments("zeros", "00"),
                arguments("negative zero", "-0"), arguments("minus one", "-1"), arguments("a negative number", "-5"),
                arguments("a plus sign", "+1"), arguments("a leading space", " 1"), arguments("a trailing space", "1 "),
                arguments("a decimal fraction", "1.0"), arguments("an exponent", "1e3"),
                arguments("a hexadecimal number", "0x1"), arguments("a word", "invalid"), arguments("a dot", "."),
                arguments("two dots", ".."), arguments("three dots", "..."),
                arguments("a path with a query", "1/../../api/server?admin=1"), arguments("a fragment", "1#fragment"),
                arguments("a path parameter", "1;x=1"), arguments("a second parameter", "1&deviceId=2"),
                arguments("a token parameter", "a&token=other"), arguments("userinfo", "@evil.example"),
                arguments("a port", ":8080"), arguments("escaped dots", "%2e%2e"), arguments("an escaped NUL", "1%00"),
                arguments("a line break with a header", "1\r\nHost: evil.example"), arguments("a tab", "1\t"),
                arguments("a NUL", "\0"), arguments("an Arabic-Indic digit", "\u0661"),
                arguments("a fullwidth digit", "\uff11"),
                arguments("one more than the largest identifier", "9223372036854775808"),
                arguments("twenty digits", "99999999999999999999"), arguments("4096 digits", "1".repeat(4096)));
    }

    @MethodSource("noIdentifiers")
    @ParameterizedTest(name = "{0}")
    @DisplayName("when the entity is no identifier of Traccar then the attribute is an error and no server is asked")
    void whenEntityIsNoIdentifierThenAttributeIsErrorAndNoServerIsAsked(String description, String entity) {
        val values = ENTITY_ATTRIBUTES.stream().map(attribute -> valuesOf(attribute, entity, contextOfServer()))
                .toList();

        assertThat(values).containsOnly(List.of(Value.error(ERROR_INVALID_ENTITY_ID)));
        assertThat(server.requests()).isEmpty();
    }

    @Test
    @DisplayName("when the entity is no identifier then that is the error before the configuration is looked at, and it does not repeat the entity")
    void whenEntityIsNoIdentifierThenThatIsTheErrorBeforeTheConfigurationIsLookedAt() {
        val values = ENTITY_ATTRIBUTES.stream()
                .map(attribute -> valuesOf(attribute, "CLAIMED-BY-SUBJECT", contextWithoutTraccarConfig("{}")))
                .toList();

        assertThat(values).containsOnly(List.of(Value.error(ERROR_INVALID_ENTITY_ID)))
                .noneSatisfy(value -> assertThat(value.toString()).contains("CLAIMED-BY-SUBJECT"));
    }

    @MethodSource("identifiers")
    @ParameterizedTest(name = "{0} is asked for as {1}")
    @DisplayName("when the entity is an identifier then the server is asked for it in plain decimal digits")
    void whenEntityIsIdentifierThenServerIsAskedForItInPlainDecimalDigits(String entity, String sent) {
        val attributes = List.<EntityAttribute>of(TraccarPolicyInformationPoint::device,
                TraccarPolicyInformationPoint::traccarGeofence, TraccarPolicyInformationPoint::traccarPosition);

        attributes.forEach(attribute -> valuesOf(attribute, entity, contextOfServer()));

        assertThat(server.requests()).containsExactly(request("GET", "/api/devices/" + sent, AUTHORIZATION),
                request("GET", "/api/geofences/" + sent, AUTHORIZATION),
                request("GET", "/api/positions?deviceId=" + sent, AUTHORIZATION));
    }

    static List<Arguments> identifiers() {
        return List.of(arguments("1", "1"), arguments("42", "42"), arguments("01", "1"), arguments("007", "7"),
                arguments("9223372036854775807", "9223372036854775807"));
    }

    private List<Value> valuesOf(EntityAttribute attribute, String entity, AttributeAccessContext ctx) {
        return StreamAssertions.assertThat(attribute.of(pip, Value.of(entity), ctx)).drain();
    }

}
