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
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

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

    @Test
    @DisplayName("a payload that is no JSON becomes an error value")
    void whenPayloadIsNoJsonThenErrorValue() {
        val message = Mqtt5Publish.builder().topic(TOPIC).payload("{".getBytes(StandardCharsets.UTF_8)).build();

        assertThat(PayloadFormatUtility.getValueOfJson(message)).isInstanceOf(ErrorValue.class);
    }
}
