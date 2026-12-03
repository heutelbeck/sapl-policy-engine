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
package io.sapl.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.google.protobuf.CodedOutputStream;

import io.sapl.api.binary.SaplBinaryCodec;
import io.sapl.api.binary.SaplBinaryFormatException;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.Decision;
import io.sapl.api.proto.SaplProtobufCodec;
import lombok.val;

@DisplayName("Numbers on every wire")
class NumbersOnEveryWireTests {

    private static final int PROTOBUF_NUMBER = 3;

    private static final byte BIG_DECIMAL = 0x06;

    private static final int MAX_DIGITS = NumberValueLimits.MAX_DIGITS;
    private static final int MAX_SCALE  = NumberValueLimits.MAX_SCALE;

    private static final String MOST_DIGITS = "9".repeat(MAX_DIGITS);

    @ParameterizedTest(name = "{0}")
    @MethodSource("admissibleNumbers")
    @DisplayName("JSON carries every number of the value model")
    void whenNumberIsAdmissibleThenJsonCarriesIt(String description, BigDecimal number) {
        val value = new NumberValue(number);
        assertThat(ValueJsonMarshaller.json(ValueJsonMarshaller.toJsonString(value))).isEqualTo(value);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("admissibleNumbers")
    @DisplayName("protobuf carries every number of the value model")
    void whenNumberIsAdmissibleThenProtobufCarriesIt(String description, BigDecimal number) throws IOException {
        val value = new NumberValue(number);
        assertThat(SaplProtobufCodec.readValue(SaplProtobufCodec.writeValue(value))).isEqualTo(value);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("admissibleNumbers")
    @DisplayName("the binary format carries every number of the value model")
    void whenNumberIsAdmissibleThenBinaryCarriesIt(String description, BigDecimal number)
            throws SaplBinaryFormatException {
        val decision = new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY,
                new NumberValue(number));
        assertThat(SaplBinaryCodec.readAuthorizationDecision(SaplBinaryCodec.writeAuthorizationDecision(decision)))
                .isEqualTo(decision);
    }

    static Stream<Arguments> admissibleNumbers() {
        val edges = List.of(arguments("the smallest scale", "1E+" + MAX_SCALE),
                arguments("the largest scale", "1E-" + MAX_SCALE), arguments("the most digits", MOST_DIGITS),
                arguments("the most digits at the smallest scale", MOST_DIGITS + "E+" + MAX_SCALE),
                arguments("the most digits at the largest scale", MOST_DIGITS + "E-" + MAX_SCALE),
                arguments("the most digits with a decimal point inside",
                        MOST_DIGITS.substring(500) + "." + MOST_DIGITS.substring(500)),
                arguments("the longest plain notation", "9".repeat(10) + "E+" + MAX_SCALE),
                arguments("one character more than the longest plain notation", "9".repeat(11) + "E+" + MAX_SCALE),
                arguments("few digits at the largest scale", "12E-" + MAX_SCALE),
                arguments("the largest 64-bit integer", String.valueOf(Long.MAX_VALUE)),
                arguments("one beyond the largest 64-bit integer", "9223372036854775808"),
                arguments("the smallest 64-bit integer", String.valueOf(Long.MIN_VALUE)),
                arguments("one beyond the smallest 64-bit integer", "9223372036854775809"),
                arguments("a 64-bit integer held with trailing zeros", "922337203685477580700E-2"),
                arguments("the largest unscaled 64-bit integer with a scale", Long.MAX_VALUE + "E-" + MAX_SCALE),
                arguments("a small whole number", "31"), arguments("a whole number after the small ones", "32"),
                arguments("a decimal", "2.50"));
        val zeros = Stream.of("0", "0.0", "0E+" + MAX_SCALE, "0E-" + MAX_SCALE).map(BigDecimal::new)
                .map(zero -> arguments("zero held as " + zero, zero));
        return Stream.concat(zeros, edges.stream().flatMap(edge -> {
            val description = edge.get()[0];
            val number      = new BigDecimal((String) edge.get()[1]);
            return Stream.of(arguments(description, number), arguments(description + ", negated", number.negate()));
        }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inadmissibleNumbers")
    @DisplayName("JSON refuses a number just outside the value model")
    void whenNumberIsInadmissibleThenJsonRefusesIt(String description, BigDecimal number) {
        assertThat(ValueJsonMarshaller.json(number.toString())).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inadmissibleNumbers")
    @DisplayName("protobuf refuses a number just outside the value model")
    void whenNumberIsInadmissibleThenProtobufRefusesIt(String description, BigDecimal number) throws IOException {
        val buffer = new ByteArrayOutputStream();
        val output = CodedOutputStream.newInstance(buffer);
        output.writeString(PROTOBUF_NUMBER, number.toString());
        output.flush();
        val payload = buffer.toByteArray();
        assertThatThrownBy(() -> SaplProtobufCodec.readValue(payload)).isInstanceOf(IOException.class);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("inadmissibleNumbers")
    @DisplayName("the binary format refuses a number just outside the value model")
    void whenNumberIsInadmissibleThenBinaryRefusesIt(String description, BigDecimal number) throws IOException {
        val payload = binaryDecisionWithResource(number);
        assertThatThrownBy(() -> SaplBinaryCodec.readAuthorizationDecision(payload)).isInstanceOfSatisfying(
                SaplBinaryFormatException.class,
                refusal -> assertThat(refusal.getReason()).isEqualTo(SaplBinaryFormatException.Reason.INVALID_NUMBER));
    }

    static Stream<Arguments> inadmissibleNumbers() {
        val digits = "1" + "0".repeat(MAX_DIGITS - 1) + "1";
        return Stream
                .of(arguments("one digit too many", digits),
                        arguments("one digit too many with decimal places", digits + "E-500"),
                        arguments("a scale one too large", "1E-" + (MAX_SCALE + 1)),
                        arguments("a scale one too small with the most digits", MOST_DIGITS + "E+" + (MAX_SCALE + 1)))
                .map(Arguments::get).flatMap(edge -> {
                    val number = new BigDecimal((String) edge[1]);
                    return Stream.of(arguments(edge[0], number), arguments(edge[0] + ", negated", number.negate()));
                });
    }

    /** A permit whose resource is a big decimal, as a writer without limits would send it. */
    private static byte[] binaryDecisionWithResource(BigDecimal number) throws IOException {
        val unscaled = number.unscaledValue().toByteArray();
        val buffer   = new ByteArrayOutputStream();
        val output   = CodedOutputStream.newInstance(buffer);
        // The lead byte, an empty text region, PERMIT, no obligations, no advice, the tag of a big decimal.
        output.writeRawBytes(new byte[] { 0x00, 0x00, 0x01, 0x00, 0x00, BIG_DECIMAL });
        output.writeSInt32NoTag(number.scale());
        output.writeUInt32NoTag(unscaled.length);
        output.writeRawBytes(unscaled);
        output.flush();
        return buffer.toByteArray();
    }
}
