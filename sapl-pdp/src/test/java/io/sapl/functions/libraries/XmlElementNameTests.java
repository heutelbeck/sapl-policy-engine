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

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Field names written as XML element names")
class XmlElementNameTests {

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = { "{\"a b\": 1}", "{\"<y>\": 2}", """
            {"r": {"1x": 1}}""", """
            {"r": [{"a/b": 1}]}""", "{\"\": 1}", """
            {"r": {"a>b": 1}}""", "{\"-a\": 1}", "{\"a:b\": 1}" })
    @DisplayName("A field name that is not an element name is an error")
    void whenFieldNameIsNotAnElementNameThenError(String json) {
        assertThat(XmlFunctionLibrary.valToXml(ValueJsonMarshaller.json(json)))
                .isEqualTo(Value.error(XmlFunctionLibrary.ERROR_INVALID_NAME));
    }

    @Test
    @DisplayName("Letters, digits, hyphens, dots and underscores form element names")
    void whenFieldNamesAreElementNamesThenTheyAreWritten() {
        assertThat(XmlFunctionLibrary.valToXml(ValueJsonMarshaller.json("""
                {"item": {"_a-1.b": 1}}"""))).isEqualTo(Value.of("<root><item><_a-1.b>1</_a-1.b></item></root>"));
    }
}
