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
package io.sapl.pdp.configuration;

import static com.github.valfirst.slf4jtest.LoggingEvent.warn;
import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import io.sapl.pdp.configuration.PreparationResult.Rejected;

import lombok.val;

@DisplayName("A PDP without an extensions processor of its host")
class EmptyExtensionsProcessorTests {

    private static final String  PDP_ID     = "alpha";
    private static final PdpData EMPTY_DATA = new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);

    private final EmptyExtensionsProcessor processor = new EmptyExtensionsProcessor();

    @AfterEach
    @BeforeEach
    void clearLog() {
        getTestLogger(EmptyExtensionsProcessor.class).clear();
    }

    @Test
    @DisplayName("accepts a configuration with extensions it does not support, if none is required, and warns with the name of each and the PDP id")
    void whenExtensionsNotRequiredThenAcceptedAndEachWarnedWithPdpId() {
        val configuration = configuration(Map.of("upstreams", Value.EMPTY_OBJECT),
                Map.of("attributerepository", Value.EMPTY_OBJECT), Set.of());

        assertThat(processor.prepare(PDP_ID, configuration)).isInstanceOf(Accepted.class);
        assertThat(getTestLogger(EmptyExtensionsProcessor.class).getLoggingEvents()).containsExactly(
                warn(EmptyExtensionsProcessor.WARN_EXTENSION_UNSUPPORTED, "attributerepository", PDP_ID),
                warn(EmptyExtensionsProcessor.WARN_EXTENSION_UNSUPPORTED, "upstreams", PDP_ID));
    }

    @Test
    @DisplayName("rejects a configuration that requires an extension it does not support")
    void whenExtensionRequiredThenRejected() {
        val configuration = configuration(Map.of("upstreams", Value.EMPTY_OBJECT), Map.of(), Set.of("upstreams"));

        assertThat(processor.prepare(PDP_ID, configuration)).isEqualTo(
                new Rejected(EmptyExtensionsProcessor.ERROR_REQUIRED_EXTENSIONS_UNSUPPORTED.formatted("upstreams")));
    }

    @Test
    @DisplayName("accepts a configuration without extensions and warns about nothing")
    void whenNoExtensionsThenAcceptedWithoutWarning() {
        val configuration = configuration(Map.of(), Map.of(), Set.of());

        assertThat(processor.prepare(PDP_ID, configuration)).isInstanceOf(Accepted.class);
        assertThat(getTestLogger(EmptyExtensionsProcessor.class).getLoggingEvents()).isEmpty();
    }

    private static PDPConfiguration configuration(Map<String, Value> extensions, Map<String, Value> secrets,
            Set<String> required) {
        return new PDPConfiguration(PDP_ID, "cfg", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                List.of("policy \"p\" permit"), EMPTY_DATA, extensions, secrets, required);
    }
}
