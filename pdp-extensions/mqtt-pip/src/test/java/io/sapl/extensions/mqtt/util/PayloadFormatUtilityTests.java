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
package io.sapl.extensions.mqtt.util;

import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

@DisplayName("PayloadFormatUtility")
class PayloadFormatUtilityTests {

    private static final String TOPIC = "sensors/depth";

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "2.50", "12345678901234567890.5", "0.1234567890123456789012345678901234567890",
            "123456789012345678901234567890", "1E+30" })
    @DisplayName("a number in a JSON payload is kept exactly as written")
    void whenJsonPayloadHoldsNumberThenValueIsExact(String literal) {
        val message = Mqtt5Publish.builder().topic(TOPIC).payload(literal.getBytes(StandardCharsets.UTF_8)).build();

        assertThat(PayloadFormatUtility.getValueOfJson(message)).isInstanceOfSatisfying(NumberValue.class,
                number -> assertThat(number.value()).isEqualTo(new BigDecimal(literal)));
    }

    static List<Arguments> jsonPayloadsThatAreNoUtf8() {
        val document = """
                {"a":1}""";
        return List.of(arguments("UTF-16 with a byte order mark", document.getBytes(StandardCharsets.UTF_16)),
                arguments("UTF-16 big endian", document.getBytes(StandardCharsets.UTF_16BE)),
                arguments("UTF-16 little endian", document.getBytes(StandardCharsets.UTF_16LE)),
                arguments("UTF-32 big endian", document.getBytes(Charset.forName("UTF-32BE"))),
                arguments("UTF-32 little endian", document.getBytes(Charset.forName("UTF-32LE"))),
                arguments("bytes that are no valid UTF-8", new byte[] { '"', (byte) 0xC3, 0x28, '"' }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("jsonPayloadsThatAreNoUtf8")
    @DisplayName("a JSON payload is read as UTF-8 only")
    void whenJsonPayloadIsNoUtf8ThenErrorValue(String description, byte[] payload) {
        val message = Mqtt5Publish.builder().topic(TOPIC).payload(payload).build();

        assertThat(PayloadFormatUtility.getValueOfJson(message))
                .isEqualTo(Value.error(PayloadFormatUtility.ERROR_MQTT_MESSAGE_JSON_CONVERSION_FAILED));
    }

    @Test
    @DisplayName("a JSON payload that starts with the byte order mark of UTF-8 is read")
    void whenJsonPayloadStartsWithTheByteOrderMarkOfUtf8ThenItIsRead() {
        val document = "2.5".getBytes(StandardCharsets.UTF_8);
        val payload  = new byte[] { (byte) 0xEF, (byte) 0xBB, (byte) 0xBF, document[0], document[1], document[2] };
        val message  = Mqtt5Publish.builder().topic(TOPIC).payload(payload).build();

        assertThat(PayloadFormatUtility.getValueOfJson(message)).isEqualTo(Value.of(new BigDecimal("2.5")));
    }

    @Test
    @DisplayName("a payload that is no JSON becomes an error value")
    void whenPayloadIsNoJsonThenErrorValue() {
        val message = Mqtt5Publish.builder().topic(TOPIC).payload("{".getBytes(StandardCharsets.UTF_8)).build();

        assertThat(PayloadFormatUtility.getValueOfJson(message))
                .isEqualTo(Value.error(PayloadFormatUtility.ERROR_MQTT_MESSAGE_JSON_CONVERSION_FAILED));
    }
}
