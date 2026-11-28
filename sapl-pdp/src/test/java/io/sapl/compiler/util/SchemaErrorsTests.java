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

import com.networknt.schema.SchemaException;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.JsonNodeFactory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("SchemaErrors")
class SchemaErrorsTests {

    private static final String OTHER_ERROR = "Other: %s";

    @Test
    @DisplayName("a refused regular expression anywhere in the causes is described by its reason")
    void whenCauseIsRefusedPatternThenReasonIsNamed() {
        val error = new SchemaException(new RegexRefusedException("(", "reason"));
        assertThat(SchemaErrors.describe(error, OTHER_ERROR))
                .isEqualTo(SchemaErrors.ERROR_INVALID_REGULAR_EXPRESSION.formatted("reason"));
    }

    @Test
    @DisplayName("a text that could not be searched is described by the pattern and the reason")
    void whenCauseIsFailedSearchThenPatternAndReasonAreNamed() {
        val error = new SchemaException(new RegexSearchFailedException(".*", "reason"));
        assertThat(SchemaErrors.describe(error, OTHER_ERROR))
                .isEqualTo(SchemaErrors.ERROR_MATCHING_FAILED.formatted(".*", "reason"));
    }

    @Test
    @DisplayName("another exception is described by the message of the cause it only names")
    void whenMessageOnlyNamesCauseThenMessageOfCauseIsUsed() {
        val error = new SchemaException(new IllegalStateException("boom"));
        assertThat(SchemaErrors.describe(error, OTHER_ERROR)).isEqualTo(OTHER_ERROR.formatted("boom"));
    }

    @Test
    @DisplayName("an exception without a message still yields a description")
    void whenExceptionHasNoMessageThenDescriptionIsNotBlank() {
        assertThat(SchemaErrors.describe(new IllegalStateException(), "%s")).isNotBlank();
    }

    @Test
    @DisplayName("a schema with a refused pattern fails to load with the refusal as cause")
    void whenSchemaHoldsRefusedPatternThenLoadingFailsWithRefusal() {
        val registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12,
                LinearRegularExpressionFactory::applyTo);
        val schema   = JsonNodeFactory.instance.objectNode().put("pattern", "(?=a)");
        val text     = JsonNodeFactory.instance.stringNode("a");
        assertThatThrownBy(() -> registry.getSchema(schema).validate(text)).isInstanceOf(SchemaException.class)
                .hasCauseInstanceOf(RegexRefusedException.class);
    }

    @Test
    @DisplayName("a property name beyond the text limit anywhere in a value is refused")
    void whenPropertyNameIsBeyondTextLimitThenValueIsRefused() {
        val nested  = JsonNodeFactory.instance.objectNode().put("12345", 1);
        val subject = JsonNodeFactory.instance.arrayNode().add(JsonNodeFactory.instance.objectNode().set("a", nested));
        assertThatThrownBy(() -> LinearRegularExpressionFactory.requireSearchablePropertyNames(subject, 4))
                .isInstanceOf(SchemaException.class)
                .hasMessage(LinearRegularExpressionFactory.ERROR_PROPERTY_NAME_TOO_LONG);
    }

    @Test
    @DisplayName("property names within the text limit are admitted")
    void whenPropertyNamesAreWithinTextLimitThenValueIsAdmitted() {
        val subject = JsonNodeFactory.instance.objectNode().put("1234", 1);
        LinearRegularExpressionFactory.requireSearchablePropertyNames(subject, 4);
        assertThat(subject.size()).isEqualTo(1);
    }
}
