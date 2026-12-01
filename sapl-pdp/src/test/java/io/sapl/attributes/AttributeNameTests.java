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
package io.sapl.attributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeName;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.model.Value;
import lombok.val;

@DisplayName("AttributeName")
class AttributeNameTests {

    @ParameterizedTest(name = "\"{0}\" is no attribute name")
    @ValueSource(strings = { "", "now", "time.", "time.now.utc", "time.n ow" })
    void whenTextIsNoLibraryAndNameThenItIsNoAttributeName(String text) {
        assertThatThrownBy(() -> new AttributeName(text)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whenTextIsNullThenItIsNoAttributeName() {
        assertThatThrownBy(() -> new AttributeName(null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void whenTextIsLibraryAndNameThenTheNameHoldsAndPrintsIt() {
        assertThat(new AttributeName("time.now")).satisfies(name -> {
            assertThat(name.full()).isEqualTo("time.now");
            assertThat(name).hasToString("time.now").isEqualTo(new AttributeName("time.now"));
        });
    }

    @Test
    void whenAnInvocationIsCreatedFromANameThenItHoldsThatName() {
        val name       = new AttributeName("time.now");
        val options    = new AttributeOptions(Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofMillis(50), 3L,
                false);
        val context    = new AttributeAccessContext(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT, Value.EMPTY_OBJECT);
        val invocation = new AttributeFinderInvocation("pdp", "configuration", name, null, List.of(), options, context);
        assertThat(invocation.attributeName()).isSameAs(name);
    }

}
