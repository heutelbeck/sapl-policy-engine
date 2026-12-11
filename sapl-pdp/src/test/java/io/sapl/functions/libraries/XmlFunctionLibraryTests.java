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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("XmlFunctionLibrary")
class XmlFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new XmlFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("xmlToVal rejects an external-entity (XXE) payload without resolving it")
    void whenXmlHasExternalEntityThenErrorAndNoFileRead() {
        val xml = """
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <foo>&xxe;</foo>
                """;

        val result = XmlFunctionLibrary.xmlToVal(Value.of(xml));

        assertThat(result).isInstanceOf(ErrorValue.class)
                .satisfies(actual -> assertThat(((ErrorValue) actual).message()).doesNotContain("root:"));
    }

    @Test
    @DisplayName("valToXml returns an error for an error value instead of throwing")
    void whenErrorValueToXmlThenReturnsError() {
        val errorInput = Value.error("The stars are not right.");

        val result = XmlFunctionLibrary.valToXml(errorInput);

        assertThat(result).isEqualTo(Value.error(XmlFunctionLibrary.ERROR_FAILED_TO_CONVERT, errorInput));
    }

    @Test
    @DisplayName("valToXml returns an error for an undefined value instead of throwing")
    void whenUndefinedValueToXmlThenReturnsError() {
        val result = XmlFunctionLibrary.valToXml(Value.UNDEFINED);

        assertThat(result).isEqualTo(Value.error(XmlFunctionLibrary.ERROR_FAILED_TO_CONVERT, Value.UNDEFINED));
    }

    @Test
    void whenSerializedOutputExceedsMaximumThenReturnsError() {
        val object = ObjectValue.builder().put("payload", oversizedOutputText()).build();

        val result = XmlFunctionLibrary.valToXml(object);

        assertThat(result).isInstanceOfSatisfying(ErrorValue.class, error -> assertThat(error.message())

                .contains(TextOutputLimits.ERROR_OUTPUT_TOO_LARGE.formatted(TextOutputLimits.MAX_OUTPUT_CHARS)));
    }

    @Test
    void whenXmlExceedsMaxInputThenError() {
        val oversized = "<a>" + "x".repeat(2 * 1024 * 1024) + "</a>";
        val result    = XmlFunctionLibrary.xmlToVal(Value.of(oversized));

        assertThat(result)
                .isEqualTo(Value.error(TextParseLimits.ERROR_INPUT_TOO_LARGE, TextParseLimits.MAX_INPUT_CHARS));
    }

    private static Value oversizedOutputText() {
        return Value.of("a".repeat(TextOutputLimits.MAX_OUTPUT_CHARS));
    }

}
