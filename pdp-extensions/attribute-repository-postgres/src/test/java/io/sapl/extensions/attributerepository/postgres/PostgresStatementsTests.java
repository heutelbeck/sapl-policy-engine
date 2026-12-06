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
package io.sapl.extensions.attributerepository.postgres;

import static io.sapl.extensions.attributerepository.postgres.PostgresStatements.ERROR_INVALID_PREFIX;
import static io.sapl.extensions.attributerepository.postgres.PostgresStatements.MAX_PREFIX_LENGTH;
import static io.sapl.extensions.attributerepository.postgres.PostgresStatements.PREFIX_PATTERN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.extensions.attributerepository.InvalidSettingsException;
import lombok.val;

@DisplayName("The statements of the PostgreSQL attribute repository")
class PostgresStatementsTests {

    private static final String             PREFIX     = "sapl_attributes";
    private static final PostgresStatements STATEMENTS = PostgresStatements.forPrefix(PREFIX);

    static Stream<String> prefixesThatAreNoPlainName() {
        return Stream.of("", "a-b", "Attributes", "1st", "x; DROP TABLE y", "a b", "a'b", "a\"b",
                "a".repeat(MAX_PREFIX_LENGTH + 1));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @MethodSource("prefixesThatAreNoPlainName")
    @DisplayName("refuses a prefix that is no plain name, before any SQL is built")
    void whenThePrefixIsNoPlainNameThenNoStatementsAreBuilt(String prefix) {
        assertThatThrownBy(() -> PostgresStatements.forPrefix(prefix)).isInstanceOf(InvalidSettingsException.class)
                .hasMessage(ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern(), MAX_PREFIX_LENGTH));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = { "a", "_", "sapl_attributes", "t2" })
    @DisplayName("accepts a plain name as prefix")
    void whenThePrefixIsAPlainNameThenTheStatementsAreBuilt(String prefix) {
        assertThat(PostgresStatements.forPrefix(prefix).channel()).isEqualTo(prefix + "_transactions");
    }

    @Test
    @DisplayName("accepts a prefix of the longest length")
    void whenThePrefixHasTheLongestLengthThenTheStatementsAreBuilt() {
        val prefix = "a".repeat(MAX_PREFIX_LENGTH);

        assertThat(PostgresStatements.forPrefix(prefix).channel()).startsWith(prefix);
    }

    static Stream<String> statements() throws ReflectiveOperationException {
        val statements = new ArrayList<String>();
        for (RecordComponent component : PostgresStatements.class.getRecordComponents()) {
            statements.add((String) component.getAccessor().invoke(STATEMENTS));
        }
        return statements.stream();
    }

    @ParameterizedTest
    @MethodSource("statements")
    @DisplayName("fills in every placeholder of the schema except the place for filter conditions")
    void whenBuiltThenNoPlaceholderOfThePrefixRemains(String statement) {
        assertThat(statement).doesNotContain("{p}", "{version}", "{max_ttl_micros}").contains(PREFIX);
    }

    @Test
    @DisplayName("lists and counts without conditions when a filter has none")
    void whenAFilterHasNoConditionsThenTheStatementsHaveNone() {
        assertThat(List.of(STATEMENTS.list(List.of()), STATEMENTS.count(List.of())))
                .allSatisfy(statement -> assertThat(statement).doesNotContain(PostgresSchema.CONDITIONS, " AND "));
    }

    @Test
    @DisplayName("lists and counts with exactly the fixed SQL of the conditions of a filter, in their order")
    void whenAFilterHasConditionsThenTheStatementsCarryTheirFixedSql() {
        val conditions = List.of(FilterCondition.NAME_IS, FilterCondition.ENTITY_IS, FilterCondition.ARGUMENT_IS);
        val expected   = FilterCondition.NAME_IS.sql() + FilterCondition.ENTITY_IS.sql()
                + FilterCondition.ARGUMENT_IS.sql();

        assertThat(List.of(STATEMENTS.list(conditions), STATEMENTS.count(conditions)))
                .allSatisfy(statement -> assertThat(statement).contains("a.pdp_id = ?" + expected)
                        .doesNotContain(PostgresSchema.CONDITIONS));
    }

    @Test
    @DisplayName("listens and stops listening on the channel of its prefix")
    void whenBuiltThenListeningUsesTheChannelOfThePrefix() {
        assertThat(Arrays.asList(STATEMENTS.listen(), STATEMENTS.unlisten()))
                .containsExactly("LISTEN " + PREFIX + "_transactions", "UNLISTEN " + PREFIX + "_transactions");
    }
}
