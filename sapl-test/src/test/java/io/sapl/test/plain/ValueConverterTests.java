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
package io.sapl.test.plain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.Value;
import io.sapl.test.grammar.antlr.SAPLTestLexer;
import io.sapl.test.grammar.antlr.SAPLTestParser;
import io.sapl.test.grammar.antlr.SAPLTestParser.ValueContext;
import lombok.val;

@DisplayName("ValueConverter")
class ValueConverterTests {

    private static ValueContext parseValue(String literal) {
        val lexer  = new SAPLTestLexer(CharStreams.fromString(literal));
        val parser = new SAPLTestParser(new CommonTokenStream(lexer));
        return parser.value();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "1E-1001", "1E2000" })
    @DisplayName("a number literal outside the value model is refused")
    void whenNumberIsOutsideTheValueModelThenRefused(String literal) {
        val context = parseValue(literal);
        assertThatThrownBy(() -> ValueConverter.convert(context)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueConverter.ERROR_NUMBER_NOT_REPRESENTABLE.formatted(literal));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "2.50", "1E-1000", "0" })
    @DisplayName("a number literal of the value model is its value")
    void whenNumberIsOfTheValueModelThenItsValue(String literal) {
        assertThat(ValueConverter.convert(parseValue(literal))).isEqualTo(Value.ofJson(literal));
    }
}
