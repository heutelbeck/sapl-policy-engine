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
package io.sapl.pdp.configuration.source;

import static com.github.valfirst.slf4jtest.LoggingEvent.warn;

import com.github.valfirst.slf4jtest.LoggingEvent;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent;
import lombok.SneakyThrows;

import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Test helper that fails on every {@link ConfigurationEvent}.
 */
record ThrowingSubscriber(Throwable failure) implements Consumer<ConfigurationEvent> {

    static Stream<ThrowingSubscriber> all() {
        return Stream
                .of(new IllegalStateException("exception"), new StackOverflowError("overflow"),
                        new NoClassDefFoundError("linkage"), new OutOfMemoryError("memory"))
                .map(ThrowingSubscriber::new);
    }

    @Override
    @SneakyThrows
    public void accept(ConfigurationEvent event) {
        throw failure;
    }

    LoggingEvent warning(String pdpId, String eventKind) {
        return warn(SourceSubscriptions.WARN_SUBSCRIBER_THREW, pdpId, eventKind, failure.getMessage());
    }

    @SneakyThrows
    static void unchecked(Callable<?> action) {
        action.call();
    }
}
