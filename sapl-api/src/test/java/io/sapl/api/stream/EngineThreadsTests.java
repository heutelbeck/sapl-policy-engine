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
package io.sapl.api.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import lombok.SneakyThrows;
import lombok.val;

@DisplayName("EngineThreads")
class EngineThreadsTests {

    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final List<Throwable> reachedTheDefaultHandler = new CopyOnWriteArrayList<>();

    private Thread.@Nullable UncaughtExceptionHandler previousHandler;

    @BeforeEach
    void recordWhatReachesTheDefaultHandler() {
        previousHandler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> reachedTheDefaultHandler.add(error));
    }

    @AfterEach
    void restoreTheDefaultHandler() {
        Thread.setDefaultUncaughtExceptionHandler(previousHandler);
    }

    static Stream<Throwable> uncaughtFailures() {
        return Stream.of(new IllegalStateException("failed"), new StackOverflowError());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("uncaughtFailures")
    @DisplayName("an uncaught failure of an engine thread goes to the logging backend, not to the default handler")
    void whenAnEngineThreadEndsWithAnUncaughtFailureThenTheDefaultHandlerIsNotReached(Throwable failure)
            throws Exception {
        val started  = EngineThreads.startVirtual(() -> sneakyThrow(failure));
        val built    = EngineThreads.virtual().factory().newThread(() -> sneakyThrow(failure));
        val platform = EngineThreads.platform().factory().newThread(() -> sneakyThrow(failure));
        built.start();
        platform.start();

        assertThat(List.of(started.join(TIMEOUT), built.join(TIMEOUT), platform.join(TIMEOUT))).containsOnly(true);
        assertThat(reachedTheDefaultHandler).isEmpty();
    }

    @SneakyThrows
    private static void sneakyThrow(Throwable failure) {
        throw failure;
    }
}
