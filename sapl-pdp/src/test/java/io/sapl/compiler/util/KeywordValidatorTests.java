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
package io.sapl.compiler.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.CommonTokenStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.grammar.antlr.SAPLLexer;
import io.sapl.grammar.antlr.SAPLParser;

import lombok.val;

@DisplayName("KeywordValidator")
class KeywordValidatorTests {

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "import", "as", "set", "policy", "permit", "deny", "suspend", "var", "schema", "enforced",
            "obligation", "advice", "transform", "true", "false", "null", "undefined", "in", "has", "any", "all",
            "each", "for" })
    @DisplayName("A keyword that a policy can only write with backticks is refused as a name")
    void whenNameNeedsBackticksThenItIsRefused(String keyword) {
        assertThatThrownBy(() -> KeywordValidator.requireNoKeyword(keyword))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(KeywordValidator.ERROR_NAME_IS_KEYWORD.formatted(keyword));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "allPermissions", "noPermissions", "posixAll", "All", "now", "time", "_all", "all$",
            "subject", "action", "resource", "environment", "abstain", "errors", "first", "or", "priority", "propagate",
            "strict", "unanimous", "unique" })
    @DisplayName("A name that a policy writes without backticks is accepted")
    void whenNameIsWrittenWithoutBackticksThenItIsAccepted(String name) {
        assertThatCode(() -> KeywordValidator.requireNoKeyword(name)).doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "`all`", "`now`", "two words", "a.b", "==", "(", "1st", "" })
    @DisplayName("A text that is not one identifier without backticks is refused")
    void whenTextIsNotOneIdentifierThenItIsRefused(String text) {
        assertThat(KeywordValidator.isIdentifierWithoutBackticks(text)).isFalse();
    }

    static Stream<Arguments> wordsOfTheLexerAndWhetherAFunctionNameMayUseThem() {
        val vocabulary = SAPLLexer.VOCABULARY;
        return IntStream.rangeClosed(0, vocabulary.getMaxTokenType()).mapToObj(vocabulary::getLiteralName)
                .filter(literalName -> literalName != null && literalName.matches("'[a-zA-Z_$][a-zA-Z_$0-9]*'"))
                .map(literalName -> literalName.substring(1, literalName.length() - 1))
                .map(word -> arguments(word, parsesAsCallOfFunction(word)));
    }

    private static boolean parsesAsCallOfFunction(String name) {
        val lexer = new SAPLLexer(CharStreams.fromString("library." + name + "()"));
        lexer.removeErrorListeners();
        val parser = new SAPLParser(new CommonTokenStream(lexer));
        parser.removeErrorListeners();
        parser.expression();
        return parser.getNumberOfSyntaxErrors() == 0;
    }

    @ParameterizedTest(name = "{0} callable without backticks: {1}")
    @MethodSource("wordsOfTheLexerAndWhetherAFunctionNameMayUseThem")
    @DisplayName("A word of the lexer is accepted as a name exactly if the grammar parses a call of a function with that name")
    void whenWordOfTheLexerIsCheckedThenTheResultAgreesWithTheGrammar(String word, boolean callable) {
        assertThat(KeywordValidator.isIdentifierWithoutBackticks(word)).isEqualTo(callable);
    }
}
