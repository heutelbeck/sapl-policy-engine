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
package io.sapl.functions.libraries;

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("XML null markers")
class XmlNilAttributeTests {

    @ParameterizedTest(name = "attributes {0}")
    @ValueSource(strings = { "s:nil=\"true\" note=\"desk\"", "note=\"desk\" s:nil=\"true\"" })
    @DisplayName("A null marker applies in any attribute position")
    void whenReadingANilElementThenItsAttributePositionDoesNotChangeTheValue(String attributes) {
        val xml = "<root xmlns:s=\"http://www.w3.org/2001/XMLSchema-instance\"><room " + attributes + "/></root>";
        assertThat(XmlFunctionLibrary.xmlToVal((TextValue) Value.of(xml)))
                .isEqualTo(ValueJsonMarshaller.json("{\"room\":null}"));
    }
}
