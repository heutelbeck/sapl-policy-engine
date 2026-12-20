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
package io.sapl.pdp.remote;

import static io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.ERROR_INVALID_BACKOFF;
import static io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.ERROR_INVALID_INACTIVITY_TIMEOUT;
import static io.sapl.pdp.remote.RemoteHttpReactivePolicyDecisionPoint.ERROR_INVALID_TIMEOUT;
import static java.util.function.Function.identity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.function.ObjIntConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import lombok.val;

@DisplayName("HTTP remote PDP retry and timeout settings")
class RemoteHttpTimingTests {

    private final RemoteHttpReactivePolicyDecisionPoint client = RemoteHttpReactivePolicyDecisionPoint.builder()
            .build();

    @AfterEach
    void closeClient() {
        client.close();
    }

    static Stream<Arguments> invalidSettings() {
        return Stream.of(
                invalid("first backoff", RemoteHttpReactivePolicyDecisionPoint::setFirstBackoffMillis,
                        ERROR_INVALID_BACKOFF, -1, 0, 3),
                invalid("maximum backoff", RemoteHttpReactivePolicyDecisionPoint::setMaxBackOffMillis,
                        ERROR_INVALID_BACKOFF, -1, 0, 1),
                invalid("timeout", RemoteHttpReactivePolicyDecisionPoint::setTimeoutMillis, ERROR_INVALID_TIMEOUT, -1,
                        0),
                invalid("inactivity timeout", RemoteHttpReactivePolicyDecisionPoint::setInactivityTimeoutMillis,
                        ERROR_INVALID_INACTIVITY_TIMEOUT, -1, 0))
                .flatMap(identity());
    }

    private static Stream<Arguments> invalid(String name, ObjIntConsumer<RemoteHttpReactivePolicyDecisionPoint> change,
            String error, int... values) {
        return IntStream.of(values).mapToObj(value -> arguments(name, change, value, error));
    }

    @MethodSource("invalidSettings")
    @ParameterizedTest(name = "{0} of {2} ms")
    @DisplayName("An invalid duration is refused without changing the settings")
    void whenDurationIsInvalidThenKeepPreviousSettings(String name,
            ObjIntConsumer<RemoteHttpReactivePolicyDecisionPoint> change, int millis, String error) {
        client.setFirstBackoffMillis(2);
        client.setMaxBackOffMillis(2);
        val timeout    = client.getTimeoutMillis();
        val inactivity = client.getInactivityTimeoutMillis();

        assertThatThrownBy(() -> change.accept(client, millis)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(error);
        assertThat(client).returns(2, RemoteHttpReactivePolicyDecisionPoint::getFirstBackoffMillis)
                .returns(2, RemoteHttpReactivePolicyDecisionPoint::getMaxBackOffMillis)
                .returns(timeout, RemoteHttpReactivePolicyDecisionPoint::getTimeoutMillis)
                .returns(inactivity, RemoteHttpReactivePolicyDecisionPoint::getInactivityTimeoutMillis);
    }

    @ParameterizedTest(name = "{0} ms")
    @ValueSource(ints = { 1, Integer.MAX_VALUE })
    @DisplayName("Both duration limits and equal backoffs are accepted")
    void whenDurationIsAtLimitThenAcceptIt(int millis) {
        client.setFirstBackoffMillis(1);
        client.setMaxBackOffMillis(millis);
        client.setFirstBackoffMillis(millis);
        client.setTimeoutMillis(millis);
        client.setInactivityTimeoutMillis(millis);

        assertThat(client).returns(millis, RemoteHttpReactivePolicyDecisionPoint::getFirstBackoffMillis)
                .returns(millis, RemoteHttpReactivePolicyDecisionPoint::getMaxBackOffMillis)
                .returns(millis, RemoteHttpReactivePolicyDecisionPoint::getTimeoutMillis)
                .returns(millis, RemoteHttpReactivePolicyDecisionPoint::getInactivityTimeoutMillis);
    }
}
