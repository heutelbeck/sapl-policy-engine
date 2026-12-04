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
package io.sapl.attributes.broker.pip;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.sapl.api.stream.LatestSlotStream;

@DisplayName("AttributeFinderSpecification")
class AttributeFinderSpecificationTests {

    private static AttributeFinderSpecification specification(String namespace, String attributeName) {
        return new AttributeFinderSpecification(namespace, attributeName, true, List.of(), null,
                invocation -> new LatestSlotStream<>());
    }

    @ParameterizedTest(name = "namespace ''{0}'', attribute ''{1}''")
    @CsvSource({ "'has space', color", "palette, 'has space'", "'', color", "palette, ''" })
    @DisplayName("a specification whose name is no valid qualified name is refused")
    void whenTheNameIsNoValidQualifiedNameThenTheSpecificationIsRefused(String namespace, String attributeName) {
        assertThatThrownBy(() -> specification(namespace, attributeName)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("a specification with a valid qualified name is accepted")
    void whenTheNameIsAValidQualifiedNameThenTheSpecificationIsAccepted() {
        assertThatCode(() -> specification("palette", "color")).doesNotThrowAnyException();
    }
}
