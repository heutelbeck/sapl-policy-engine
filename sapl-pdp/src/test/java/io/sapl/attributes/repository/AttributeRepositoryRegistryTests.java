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
package io.sapl.attributes.repository;

import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_ALLOW_AND_DENY;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_DEFAULT_NOT_REGISTERED;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_DUPLICATE_NAME;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_INVALID_PDP_ID;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_NAME_BLANK;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_NAME_MISSING;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_NOT_ALLOWED;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_NOT_REGISTERED;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.ERROR_REPOSITORY_SHARED;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.attributes.repository.RepositoryCallbacks.ERROR_LISTENER_ALREADY_REGISTERED;
import static io.sapl.attributes.repository.RepositoryTestSupport.A;
import static io.sapl.attributes.repository.RepositoryTestSupport.PDP_ID;
import static io.sapl.attributes.repository.RepositoryTestSupport.WAIT;
import static io.sapl.attributes.repository.RepositoryTestSupport.present;
import static io.sapl.attributes.repository.RepositoryTestSupport.putAndWait;
import static io.sapl.attributes.repository.RepositoryTestSupport.subscribeAndWait;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.attributes.repository.AttributeRepositoryRegistry.Builder;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("The registry of the attribute repository instances of a PDP")
class AttributeRepositoryRegistryTests {

    private static final String ALPHA   = "alpha";
    private static final String BETA    = "beta";
    private static final String REDIS   = "redis";
    private static final String MONGO   = "mongo";
    private static final String NO_ID   = "no pdp id";
    private static final String FAILURE = "The database is gone.";

    @Mock
    AttributeRepository redis;

    @Mock
    AttributeRepository mongo;

    @Mock
    AttributeRepositoryRegistry.Listener listener;

    @Captor
    ArgumentCaptor<RepositoryListener> ofRedis;

    @Captor
    ArgumentCaptor<RepositoryListener> ofMongo;

    @Nested
    @DisplayName("built without a registration")
    class WithoutARegistration {

        @Test
        @DisplayName("has the instance volatile in memory as its default instance and gives it to every PDP id")
        void whenNothingRegisteredThenTheInstanceVolatileInMemoryIsTheDefault() {
            try (val registry = AttributeRepositoryRegistry.builder().build()) {
                assertThat(registry).returns(VOLATILE, AttributeRepositoryRegistry::defaultRepositoryName)
                        .extracting(r -> r.repositoryFor(ALPHA, VOLATILE)).isInstanceOfSatisfying(Registered.class,
                                registered -> assertThat(registered).returns(VOLATILE, Registered::name)
                                        .extracting(Registered::repository)
                                        .isInstanceOf(InMemoryAttributeRepository.class));
            }
        }

        @Test
        @DisplayName("gives no instance without a name")
        void whenNoNameThenNone() {
            try (val registry = AttributeRepositoryRegistry.builder().build()) {
                assertThat(registry.repositoryFor(ALPHA, null)).isEqualTo(none(ERROR_NAME_MISSING));
            }
        }

        @Test
        @DisplayName("gives no instance for another name")
        void whenAnotherNameThenNone() {
            try (val registry = AttributeRepositoryRegistry.builder().build()) {
                assertThat(registry.repositoryFor(ALPHA, REDIS)).isEqualTo(none(ERROR_NOT_REGISTERED, REDIS));
            }
        }
    }

    @Nested
    @DisplayName("built with registered instances")
    class WithRegisteredInstances {

        @Test
        @DisplayName("gives an instance under its name and keeps the instance volatile as the default")
        void whenInstanceRegisteredThenItsNameGivesItAndVolatileStaysTheDefault() {
            try (val registry = AttributeRepositoryRegistry.builder().register(REDIS, redis).build()) {
                assertThat(registry).returns(redis, r -> repositoryOf(r, REDIS)).returns(VOLATILE,
                        AttributeRepositoryRegistry::defaultRepositoryName);
            }
        }

        @Test
        @DisplayName("builds no instance volatile of its own if one is registered under that name")
        void whenVolatileRegisteredThenThatOneIsTheInstanceVolatile() {
            try (val registry = AttributeRepositoryRegistry.builder().register(VOLATILE, redis).build()) {
                assertThat(repositoryOf(registry, VOLATILE)).isSameAs(redis);
            }
        }

        @Test
        @DisplayName("names the default instance it was built with")
        void whenDefaultNamedThenItIsTheDefault() {
            try (val registry = AttributeRepositoryRegistry.builder().register(REDIS, redis).defaultRepository(REDIS)
                    .build()) {
                assertThat(registry.defaultRepositoryName()).isEqualTo(REDIS);
            }
        }

        @Test
        @DisplayName("has no instance volatile if it is built without one")
        void whenBuiltWithoutVolatileThenTheNameVolatileGivesNone() {
            try (val registry = AttributeRepositoryRegistry.builder().register(REDIS, redis).defaultRepository(REDIS)
                    .noVolatile().build()) {
                assertThat(registry.repositoryFor(ALPHA, VOLATILE)).isEqualTo(none(ERROR_NOT_REGISTERED, VOLATILE));
            }
        }
    }

    @Nested
    @DisplayName("with a listener")
    class WithAListener {

        @Test
        @DisplayName("tells a change of the instance volatile it built itself with the name volatile")
        void whenValueOfTheBuiltInstanceVolatileChangesThenListenerIsToldWithTheNameVolatile() {
            try (val registry = AttributeRepositoryRegistry.builder().build()) {
                registry.registerListener(listener);
                val repository = requireNonNull(repositoryOf(registry, VOLATILE));
                subscribeAndWait(repository, A);

                putAndWait(repository, A, 7);

                verify(listener, timeout(WAIT.toMillis())).onChange(VOLATILE, PDP_ID, Map.of(A, present(7)));
            }
        }

        @Test
        @DisplayName("tells a change of each registered instance with the name of that instance")
        void whenRepositoryOfAnInstanceTellsAChangeThenListenerIsToldWithTheNameOfTheInstance() {
            val changes = Map.<AttributeAddress, AttributeValue>of(A, present(7));
            try (val registry = AttributeRepositoryRegistry.builder().register(REDIS, redis).register(MONGO, mongo)
                    .build()) {
                registry.registerListener(listener);
                verify(redis).registerListener(ofRedis.capture());
                verify(mongo).registerListener(ofMongo.capture());

                ofRedis.getValue().onChange(ALPHA, changes);
                ofMongo.getValue().onChange(BETA, changes);

                verify(listener).onChange(REDIS, ALPHA, changes);
                verify(listener).onChange(MONGO, BETA, changes);
            }
        }

        @Test
        @DisplayName("refuses a second listener")
        void whenSecondListenerRegisteredThenRefused() {
            try (val registry = AttributeRepositoryRegistry.builder().build()) {
                registry.registerListener(listener);

                assertThatThrownBy(() -> registry.registerListener(listener)).isInstanceOf(IllegalStateException.class)
                        .hasMessage(ERROR_LISTENER_ALREADY_REGISTERED);
            }
        }
    }

    @Nested
    @DisplayName("asked by a PDP id")
    class AskedByAPdpId {

        @MethodSource("allowed")
        @ParameterizedTest(name = "{0}")
        @DisplayName("gives the instance to a PDP id that may use it")
        void whenPdpIdMayUseTheInstanceThenItGetsIt(String description,
                BiFunction<Builder, AttributeRepository, Builder> registration, String pdpId) {
            try (val registry = registration.apply(AttributeRepositoryRegistry.builder(), redis).build()) {
                assertThat(repositoryOf(registry, pdpId, REDIS)).isSameAs(redis);
            }
        }

        static Stream<Arguments> allowed() {
            return Stream.of(arguments("an instance without PDP ids, any PDP id", registeredForAll(), ALPHA),
                    arguments("an instance that allows alpha, alpha", registeredAllowingAlpha(), ALPHA),
                    arguments("an instance that denies alpha, beta", registeredDenyingAlpha(), BETA));
        }

        @MethodSource("refused")
        @ParameterizedTest(name = "{0}")
        @DisplayName("gives no instance to a PDP id that may not use it")
        void whenPdpIdMayNotUseTheInstanceThenNone(String description,
                BiFunction<Builder, AttributeRepository, Builder> registration, String pdpId) {
            try (val registry = registration.apply(AttributeRepositoryRegistry.builder(), redis).build()) {
                assertThat(registry.repositoryFor(pdpId, REDIS)).isEqualTo(none(ERROR_NOT_ALLOWED, REDIS, pdpId));
            }
        }

        static Stream<Arguments> refused() {
            return Stream.of(arguments("an instance that allows alpha, beta", registeredAllowingAlpha(), BETA),
                    arguments("an instance that denies alpha, alpha", registeredDenyingAlpha(), ALPHA));
        }

        private static BiFunction<Builder, AttributeRepository, Builder> registeredForAll() {
            return (builder, repository) -> builder.register(REDIS, repository);
        }

        private static BiFunction<Builder, AttributeRepository, Builder> registeredAllowingAlpha() {
            return (builder, repository) -> builder.registerAllowing(REDIS, repository, Set.of(ALPHA));
        }

        private static BiFunction<Builder, AttributeRepository, Builder> registeredDenyingAlpha() {
            return (builder, repository) -> builder.registerDenying(REDIS, repository, Set.of(ALPHA));
        }
    }

    @Nested
    @DisplayName("refuses")
    class Refuses {

        @NullSource
        @ValueSource(strings = { "", "  ", "\u00a0\u001c" })
        @ParameterizedTest(name = "the name [{0}]")
        @DisplayName("an instance without a name")
        void whenNameBlankThenRefused(@Nullable String name) {
            val builder = AttributeRepositoryRegistry.builder();

            assertThatThrownBy(() -> builder.register(name, redis)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ERROR_NAME_BLANK);
        }

        @Test
        @DisplayName("an instance without a repository")
        void whenRepositoryNullThenRefused() {
            val builder = AttributeRepositoryRegistry.builder();

            assertThatThrownBy(() -> builder.register(REDIS, null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        @DisplayName("a second instance under the same name")
        void whenNameRegisteredTwiceThenRefused() {
            val builder = AttributeRepositoryRegistry.builder().register(REDIS, redis);

            assertThatThrownBy(() -> builder.register(REDIS, mongo)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ERROR_DUPLICATE_NAME.formatted(REDIS));
        }

        @Test
        @DisplayName("a second instance with the repository of another instance")
        void whenRepositoryRegisteredUnderTwoNamesThenRefused() {
            val builder = AttributeRepositoryRegistry.builder().register(REDIS, redis);

            assertThatThrownBy(() -> builder.register(MONGO, redis)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ERROR_REPOSITORY_SHARED.formatted(REDIS, MONGO));
        }

        @MethodSource("registrationsWithNoPdpId")
        @ParameterizedTest(name = "{0}")
        @DisplayName("an instance that allows or denies an entry that is no PDP id")
        void whenEntryIsNoPdpIdThenRefused(String description,
                BiFunction<Builder, AttributeRepository, Builder> registration) {
            val builder = AttributeRepositoryRegistry.builder();

            assertThatThrownBy(() -> registration.apply(builder, redis)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ERROR_INVALID_PDP_ID.formatted(REDIS));
        }

        static Stream<Arguments> registrationsWithNoPdpId() {
            return Stream.of(
                    arguments("allowed",
                            (BiFunction<Builder, AttributeRepository, Builder>) (builder, repository) -> builder
                                    .registerAllowing(REDIS, repository, Set.of(ALPHA, NO_ID))),
                    arguments("denied", (BiFunction<Builder, AttributeRepository, Builder>) (builder,
                            repository) -> builder.registerDenying(REDIS, repository, Set.of(ALPHA, NO_ID))));
        }

        @Test
        @DisplayName("an instance with both allowed and denied PDP ids")
        void whenBothAllowedAndDeniedThenRefused() {
            val allow = Set.of(ALPHA);
            val deny  = Set.of(BETA);

            assertThatThrownBy(() -> new Registered(REDIS, redis, allow, deny))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage(ERROR_ALLOW_AND_DENY.formatted(REDIS));
        }

        @Test
        @DisplayName("a default instance that is not registered")
        void whenDefaultNotRegisteredThenRefused() {
            val builder = AttributeRepositoryRegistry.builder().register(REDIS, redis).defaultRepository(MONGO);

            assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ERROR_DEFAULT_NOT_REGISTERED.formatted(MONGO));
        }

        @Test
        @DisplayName("to be built without the instance volatile and without another default instance")
        void whenBuiltWithoutVolatileAndWithoutDefaultThenRefused() {
            val builder = AttributeRepositoryRegistry.builder().register(REDIS, redis).noVolatile();

            assertThatThrownBy(builder::build).isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(ERROR_DEFAULT_NOT_REGISTERED.formatted(VOLATILE));
        }
    }

    @Nested
    @DisplayName("when it is closed")
    class Closing {

        @Test
        @DisplayName("closes the repository of every instance")
        void whenClosedThenEveryRepositoryIsClosed() {
            val registry = AttributeRepositoryRegistry.builder().register(REDIS, redis).register(MONGO, mongo).build();

            registry.close();

            verify(redis).close();
            verify(mongo).close();
        }

        @Test
        @DisplayName("closes every repository even if each one fails to close")
        void whenRepositoriesFailToCloseThenEveryOneIsStillClosed() {
            doThrow(new IllegalStateException(FAILURE)).when(redis).close();
            doThrow(new IllegalStateException(FAILURE)).when(mongo).close();
            val registry = AttributeRepositoryRegistry.builder().register(REDIS, redis).register(MONGO, mongo).build();

            assertThatCode(registry::close).doesNotThrowAnyException();

            verify(redis).close();
            verify(mongo).close();
        }

    }

    private static None none(String message, Object... arguments) {
        return new None(message.formatted(arguments));
    }

    private static @Nullable AttributeRepository repositoryOf(AttributeRepositoryRegistry registry,
            @Nullable String name) {
        return repositoryOf(registry, ALPHA, name);
    }

    private static @Nullable AttributeRepository repositoryOf(AttributeRepositoryRegistry registry, String pdpId,
            @Nullable String name) {
        return registry.repositoryFor(pdpId, name) instanceof

        Registered(var registered, var repository, var allow, var deny) ? repository : null;
    }
}
