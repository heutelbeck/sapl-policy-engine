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
package io.sapl.api.binary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.function.Function;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.binary.WireCases.Case;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.model.jackson.SaplJacksonModule;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.proto.SaplProtobufCodec;
import lombok.val;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("Wire cases shared with the Rust engine in JSON and protobuf")
class JsonAndProtobufWireCasesTests {

    private static final int MAX_SUBSCRIPTIONS = 256;

    private static final String REFUSED = "refused";

    private static final HexFormat  HEX  = HexFormat.ofDelimiter(" ");
    private static final JsonMapper JSON = JsonMapper
            .builder(JsonFactory.builder().streamReadConstraints(ValueJsonMarshaller.STREAM_READ_CONSTRAINTS)
                    .streamWriteConstraints(ValueJsonMarshaller.STREAM_WRITE_CONSTRAINTS).build())
            .addModule(new SaplJacksonModule()).build();

    @FunctionalInterface
    interface Coding {
        Object run() throws IOException;
    }

    /** The result of reading or writing, or the word for a refusal. The reason is not compared. */
    private static Object outcome(Coding coding) {
        try {
            return coding.run();
        } catch (IOException | RuntimeException refusal) {
            return REFUSED;
        }
    }

    /** The document as the bytes an HTTP request carries. */
    private static byte[] utf8(Case vector) {
        return vector.document().getBytes(StandardCharsets.UTF_8);
    }

    private static Object expected(Case vector, Function<Case, Object> accepted) {
        if (WireCases.field(vector.expectation(), REFUSED).isPresent()) {
            return REFUSED;
        }
        return accepted.apply(vector);
    }

    static Stream<Case> jsonSubscriptions() {
        return WireCases.casesIn("subscriptions-json.cases").stream();
    }

    static Stream<Case> protobufSubscriptions() {
        return WireCases.casesIn("subscriptions-protobuf.cases").stream();
    }

    static Stream<Case> jsonMultiSubscriptions() {
        return WireCases.casesIn("multi-subscriptions-json.cases").stream();
    }

    static Stream<Case> protobufMultiSubscriptions() {
        return WireCases.casesIn("multi-subscriptions-protobuf.cases").stream();
    }

    static Stream<Case> decisions() {
        return WireCases.casesIn("decisions.cases").stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("jsonSubscriptions")
    @DisplayName("a JSON subscription reads as its parts or is refused")
    void whenJsonSubscriptionIsReadThenItGivesItsPartsOrIsRefused(Case vector) {
        val read = outcome(() -> WireCases.asStated(JSON.readValue(utf8(vector), AuthorizationSubscription.class)));
        assertThat(read).isEqualTo(expected(vector, WireCases::subscriptionOf));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("protobufSubscriptions")
    @DisplayName("a protobuf subscription reads as its parts or is refused")
    void whenProtobufSubscriptionIsReadThenItGivesItsPartsOrIsRefused(Case vector) {
        val payload = WireCases.bytesOfHex(vector.document());
        val read    = outcome(() -> WireCases.asStated(SaplProtobufCodec.readAuthorizationSubscription(payload)));
        assertThat(read).isEqualTo(expected(vector, WireCases::subscriptionOf));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("jsonMultiSubscriptions")
    @DisplayName("a JSON multi-subscription reads as its ids or is refused")
    void whenJsonMultiSubscriptionIsReadThenItGivesItsIdsOrIsRefused(Case vector) {
        val read = outcome(() -> WireCases.ids(JSON.readValue(utf8(vector), MultiAuthorizationSubscription.class)));
        assertThat(read).isEqualTo(expected(vector, WireCases::idsOf));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("protobufMultiSubscriptions")
    @DisplayName("a protobuf multi-subscription reads as its ids or is refused")
    void whenProtobufMultiSubscriptionIsReadThenItGivesItsIdsOrIsRefused(Case vector) {
        val payload = WireCases.bytesOfHex(vector.document());
        val read    = outcome(
                () -> WireCases.ids(SaplProtobufCodec.readMultiAuthorizationSubscription(payload, MAX_SUBSCRIPTIONS)));
        assertThat(read).isEqualTo(expected(vector, WireCases::idsOf));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisions")
    @DisplayName("a decision is written in JSON as stated or is refused")
    void whenDecisionIsWrittenInJsonThenItGivesItsStatedForm(Case vector) {
        val stated  = WireCases.field(vector.expectation(), "json").orElseThrow();
        val written = outcome(() -> JSON.writeValueAsString(WireCases.decisionOf(vector)));
        assertThat(written).isEqualTo(stated);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisions")
    @DisplayName("a decision is written in protobuf byte for byte and reads back unchanged")
    void whenDecisionIsWrittenInProtobufThenItGivesItsStatedBytesAndReadsBack(Case vector) throws IOException {
        val decision = WireCases.decisionOf(vector);
        val stated   = WireCases.form(vector.expectation(), "protobuf");
        assumeThat(stated).isPresent();
        val written = SaplProtobufCodec.writeAuthorizationDecision(decision);
        assertThat(HEX.formatHex(written)).isEqualTo(HEX.formatHex(stated.get()));
        assertThat(SaplProtobufCodec.readAuthorizationDecision(stated.get())).isEqualTo(decision);
    }
}
