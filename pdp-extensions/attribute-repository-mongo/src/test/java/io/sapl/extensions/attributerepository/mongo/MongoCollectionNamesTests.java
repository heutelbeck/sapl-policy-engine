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
package io.sapl.extensions.attributerepository.mongo;

import static io.sapl.extensions.attributerepository.mongo.MongoCollectionNames.ERROR_INVALID_PREFIX;
import static io.sapl.extensions.attributerepository.mongo.MongoCollectionNames.PREFIX_PATTERN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.extensions.attributerepository.InvalidSettingsException;
import lombok.val;

@DisplayName("The collection names of the MongoDB attribute repository")
class MongoCollectionNamesTests {

    static Stream<String> prefixesThatAreNoPlainName() {
        return Stream.of("", "a-b", "a.b", "1st", "a$b", "a b", "\u00e4b", "a".repeat(42));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @MethodSource("prefixesThatAreNoPlainName")
    @DisplayName("refuses a prefix that is no plain name, before any name is built")
    void whenThePrefixIsNoPlainNameThenNoNamesAreBuilt(String prefix) {
        assertThatThrownBy(() -> MongoCollectionNames.forPrefix(prefix)).isInstanceOf(InvalidSettingsException.class)
                .hasMessage(ERROR_INVALID_PREFIX.formatted(prefix, PREFIX_PATTERN.pattern()));
    }

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = { "a", "_", "Sapl_Attributes", "t2" })
    @DisplayName("accepts a plain name as prefix")
    void whenThePrefixIsAPlainNameThenTheNamesAreBuilt(String prefix) {
        assertThat(MongoCollectionNames.forPrefix(prefix).values()).isEqualTo(prefix + "_values");
    }

    @Test
    @DisplayName("names every collection after the prefix")
    void whenBuiltThenEveryCollectionIsNamedAfterThePrefix() {
        val names = MongoCollectionNames.forPrefix("sapl");

        assertThat(List.of(names.values(), names.receipts(), names.transactions(), names.sequenceNumbers()))
                .containsExactly("sapl_values", "sapl_receipts", "sapl_transactions", "sapl_sequence_numbers");
    }
}
