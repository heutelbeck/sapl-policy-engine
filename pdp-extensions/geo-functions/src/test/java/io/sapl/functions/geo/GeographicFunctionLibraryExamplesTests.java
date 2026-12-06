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
package io.sapl.functions.geo;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.functions.Function;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.pdp.PolicyDecisionPointBuilder;
import lombok.val;

@DisplayName("Documented examples of the geographic function library")
class GeographicFunctionLibraryExamplesTests {

    private static final Pattern EXAMPLE = Pattern.compile("```sapl\n(.*?)```", Pattern.DOTALL);

    static Stream<Arguments> functions() {
        return Arrays.stream(GeographicFunctionLibrary.class.getMethods())
                .filter(method -> method.isAnnotationPresent(Function.class))
                .map(method -> Arguments.arguments(method.toString(), exampleOf(method)));
    }

    @MethodSource("functions")
    @ParameterizedTest(name = "{0}")
    @DisplayName("the example of a function permits")
    void whenExampleIsEvaluatedThenItPermits(String function, String example) throws Exception {
        val components = PolicyDecisionPointBuilder.withDefaults().withFunctionLibrary(new GeographicFunctionLibrary())
                .withCombiningAlgorithm(CombiningAlgorithm.DEFAULT).withPolicy(example).build();
        val decision   = components.pdp().decideOnce(AuthorizationSubscription.of("user", "read", "data"));
        assertThat(decision.decision()).isEqualTo(Decision.PERMIT);
    }

    private static String exampleOf(Method method) {
        val matcher = EXAMPLE.matcher(method.getAnnotation(Function.class).docs());
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }
}
