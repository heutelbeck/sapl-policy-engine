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
package io.sapl.spring.pdp.embedded;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.NumberValueLimits;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

@DisplayName("JSON mapper of an application with an embedded PDP")
class PdpObjectMapperAutoConfigurationTests {

    @Test
    @DisplayName("reads values at the limits of the value model")
    void whenMapperIsBuiltThenItReadsValuesAtTheLimitsOfTheValueModel() {
        val nested = "[".repeat(ValueJsonMarshaller.MAX_DEPTH) + "]".repeat(ValueJsonMarshaller.MAX_DEPTH);
        val suffix = "e+10";
        val number = "-1." + "1".repeat(NumberValueLimits.MAX_NUMBER_LENGTH - "-1.".length() - suffix.length() - 5)
                + suffix;
        new ApplicationContextRunner()
                .withConfiguration(
                        AutoConfigurations.of(JacksonAutoConfiguration.class, PdpObjectMapperAutoConfiguration.class))
                .run(context -> {
                    val mapper = context.getBean(JsonMapper.class);
                    assertThat(List.of(mapper.readValue(nested, Value.class), mapper.readValue(number, Value.class)))
                            .satisfiesExactly(value -> assertThat(value).isInstanceOf(ArrayValue.class),
                                    value -> assertThat(value).isInstanceOf(NumberValue.class));
                });
    }
}
