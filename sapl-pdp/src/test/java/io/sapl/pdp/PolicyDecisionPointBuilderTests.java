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
package io.sapl.pdp;

import static io.sapl.attributes.repository.PublishResult.Reason.CLOSED;
import static io.sapl.api.pdp.StreamingPolicyDecisionPoint.DEFAULT_PDP_ID;
import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.attributes.repository.RegistryTestSupport.registryOf;
import static io.sapl.pdp.PolicyDecisionPointBuilder.ERROR_ATTRIBUTE_BROKER_WITHOUT_REPOSITORIES;
import static io.sapl.pdp.PolicyDecisionPointBuilder.ERROR_REGISTRY_WITH_NO_REPOSITORIES;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.awaitility.Awaitility.await;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.gen.OctetKeyPairGenerator;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.functions.ResolvedFunction;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.api.pdp.TracedDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.api.pdp.configuration.UnknownProvenance;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.attributes.broker.pip.PipLoadException;
import io.sapl.attributes.broker.pip.PolicyInformationPointAttributeBroker;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.attributes.repository.InMemoryAttributeRepository;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.Transaction;
import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.pdp.configuration.PdpState;
import io.sapl.pdp.configuration.PdpStatus;
import io.sapl.pdp.configuration.bundle.BundleBuilder;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.configuration.source.PDPConfigurationSource;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.pdp.plugins.MutablePluginsSource;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.PluginsSource;
import io.sapl.secrets.SecretSealing;
import io.sapl.secrets.SecretSealingException;
import io.sapl.secrets.ValueSealer;

import lombok.val;

@DisplayName("PolicyDecisionPointBuilder")
class PolicyDecisionPointBuilderTests {

    @Test
    @DisplayName("build fails fast with a clear error when the plugins source never delivers a bundle")
    void whenPluginsSourceNeverDeliversThenBuildFailsClosed() {
        val nonDeliveringSource = new PluginsSource() {
                                    @Override
                                    public void subscribe(Consumer<PluginsBundle> listener) {
                                        // Violates deliver-on-subscribe, leaving the voter source without a plugins
                                        // bundle.
                                    }

                                    @Override
                                    public void unsubscribe(Consumer<PluginsBundle> listener) {
                                        // no-op
                                    }

                                    @Override
                                    public void close() {
                                        // no-op
                                    }

                                    @Override
                                    public boolean isClosed() {
                                        return false;
                                    }
                                };
        val builder             = PolicyDecisionPointBuilder.withDefaults().withPluginsSource(nonDeliveringSource);
        assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                .hasMessage(PolicyDecisionPointBuilder.ERROR_NO_PLUGINS_AVAILABLE);
    }

    @Test
    @DisplayName("the HTTP client of the default policy information points gives a connection 10 seconds to be established")
    void whenDefaultPipsAreWiredThenTheirHttpClientConnectsWithinTenSeconds() {
        try (val httpClient = PolicyDecisionPointBuilder.httpClientOfDefaultPips()) {
            assertThat(httpClient.connectTimeout()).contains(Duration.ofSeconds(10));
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("the coarse clock runs only for the lifetime of the built PDP")
    void whenCoarseTimestampsSelectedThenUpdaterRunsOnlyWhilePdpIsOpen() throws InterruptedException {
        val existing    = coarseClockUpdaters();
        val builder     = PolicyDecisionPointBuilder.withoutDefaults().withCoarseTimestamps();
        val beforeBuild = coarseClockUpdaters();

        try (val components = builder.build()) {
            assertThat(beforeBuild).isSubsetOf(existing);
            assertThat(components.timestampSource()).isInstanceOf(CoarseClock.class);
            assertThat(coarseClockUpdaters()).filteredOn(thread -> !existing.contains(thread)).hasSize(1);
        }
        assertNoNewUpdaters(existing);
    }

    @Test
    @Timeout(10)
    @DisplayName("replacing coarse timestamps with a supplied clock leaves no updater running")
    void whenCoarseTimestampsReplacedThenNoUpdaterRemains() throws InterruptedException {
        val existing = coarseClockUpdaters();
        val clock    = Clock.systemUTC();
        val builder  = PolicyDecisionPointBuilder.withoutDefaults().withCoarseTimestamps().withTimestampSource(clock);

        try (val components = builder.build()) {
            assertThat(components.timestampSource()).isSameAs(clock);
        }
        assertNoNewUpdaters(existing);
    }

    @Timeout(10)
    @MethodSource("failedBuilds")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a failed build stops its coarse clock updater")
    void whenBuildFailsThenCoarseClockStops(String description, PolicyDecisionPointBuilder builder,
            Class<? extends RuntimeException> failure) throws InterruptedException {
        val existing = coarseClockUpdaters();
        builder.withCoarseTimestamps();

        assertThatThrownBy(builder::build).isInstanceOf(failure);
        assertNoNewUpdaters(existing);
    }

    static Stream<Arguments> failedBuilds() {
        return Stream.of(
                arguments("invalid PIP",
                        PolicyDecisionPointBuilder.withoutDefaults().withPolicyInformationPoint(new Object()),
                        PipLoadException.class),
                arguments("invalid function library",
                        PolicyDecisionPointBuilder.withoutDefaults().withFunctionLibrary(new Object()),
                        IllegalStateException.class),
                arguments("invalid policy", PolicyDecisionPointBuilder.withoutDefaults().withPolicy("invalid sapl"),
                        PDPConfigurationException.class));
    }

    private static List<Thread> coarseClockUpdaters() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> "CoarseClock-updater".equals(thread.getName())).toList();
    }

    private static void assertNoNewUpdaters(List<Thread> existing) throws InterruptedException {
        for (val thread : coarseClockUpdaters()) {
            if (!existing.contains(thread)) {
                thread.join(Duration.ofSeconds(2));
            }
        }
        assertThat(coarseClockUpdaters()).isSubsetOf(existing);
    }

    @Test
    @DisplayName("a builder-created plugins source is closed by PDPComponents.close()")
    void whenBuilderOwnedPluginsSourceThenClosedOnClose() {
        val components    = PolicyDecisionPointBuilder.withDefaults().build();
        val pluginsSource = components.pluginsSource();

        assertThat(pluginsSource).isNotNull();
        assertThat(pluginsSource.isClosed()).isFalse();

        components.close();

        assertThat(pluginsSource.isClosed()).isTrue();
    }

    @Test
    @DisplayName("decision interceptors and lifecycle listeners given to the builder are closed by PDPComponents.close()")
    void whenBuilderOwnedPluginsSourceThenItsObserversAreClosedOnClose() {
        val observer   = new CloseableObserver();
        val components = PolicyDecisionPointBuilder.withDefaults().withDecisionInterceptor(observer)
                .withSubscriptionLifecycleListener(observer).build();

        components.close();

        assertThat(observer.closings).hasValue(2);
    }

    @Test
    @DisplayName("the plugins of a caller-supplied plugins source are not owned and are left open by PDPComponents.close()")
    void whenCallerOwnedPluginsSourceThenItsPluginsAreLeftOpenOnClose() {
        val broker     = new CloseableFunctionBroker();
        val observer   = new CloseableObserver();
        val plugins    = new MutablePluginsSource(new PluginsBundle(broker, List.of(observer), List.of(observer)));
        val components = PolicyDecisionPointBuilder.withDefaults().withPluginsSource(plugins).build();

        components.close();

        assertThat(components).returns(broker, PDPComponents::functionBroker)
                .returns(List.of(observer), PDPComponents::decisionInterceptors)
                .returns(List.of(observer), PDPComponents::lifecycleListeners);
        assertThat(List.of(broker.closings.get(), observer.closings.get(), plugins.isClosed())).containsExactly(0, 0,
                false);
    }

    @Test
    @DisplayName("the attribute repository registry the builder creates is closed by PDPComponents.close() so the thread of its repository in memory does not leak")
    void whenBuilderOwnedRegistryThenClosedOnClose() {
        val components = PolicyDecisionPointBuilder.withDefaults().build();
        val repository = volatileRepositoryOf(components.ownedAttributeRepositoryRegistry());

        assertThat(repositoryClosed(repository)).isFalse();

        components.close();

        assertThat(repositoryClosed(repository)).isTrue();
    }

    @Test
    @DisplayName("a caller-supplied attribute repository registry is not owned, and its repository is left open by PDPComponents.close()")
    void whenExternalRegistryThenNotOwnedAndLeftOpen() {
        val external   = new InMemoryAttributeRepository();
        val components = PolicyDecisionPointBuilder.withDefaults().withAttributeRepositoryRegistry(registryOf(external))
                .build();

        assertThat(components.ownedAttributeRepositoryRegistry()).isNull();

        components.close();

        assertThat(repositoryClosed(external)).isFalse();
        external.close();
    }

    @Test
    @DisplayName("an attribute broker given without its attribute repository registry and without stating that it has none fails the build")
    void whenAttributeBrokerGivenWithoutRegistryThenBuildFails() {
        try (val broker = new PolicyInformationPointAttributeBroker()) {
            val builder = PolicyDecisionPointBuilder.withoutDefaults().withAttributeBroker(broker);

            assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ERROR_ATTRIBUTE_BROKER_WITHOUT_REPOSITORIES);
        }
    }

    @Test
    @DisplayName("an attribute repository registry given together with the statement that there is none fails the build")
    void whenRegistryGivenWithNoRepositoriesThenBuildFails() {
        try (val registry = AttributeRepositoryRegistry.builder().build()) {
            val builder = PolicyDecisionPointBuilder.withoutDefaults().withAttributeRepositoryRegistry(registry)
                    .withNoRepositories();

            assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class)
                    .hasMessage(ERROR_REGISTRY_WITH_NO_REPOSITORIES);
        }
    }

    @ParameterizedTest(name = "a configuration that names {0} gives the state {1}")
    @CsvSource(value = { "NONE, LOADED", "volatile, LOADED", "redis, ERROR" }, nullValues = "NONE")
    @DisplayName("a PDP built without a registry has the one attribute repository instance volatile: a configuration that names it or none is accepted, one that names another instance is rejected")
    void whenBuiltWithoutRegistryThenOnlyVolatileIsAccepted(String attributeRepository, PdpState expected) {
        try (val components = PolicyDecisionPointBuilder.withoutDefaults().build()) {
            components.pdpVoterSource().loadConfiguration(configurationNaming(attributeRepository));

            assertThat(components.pdpVoterSource().getPdpStatus(DEFAULT_PDP_ID)).get().returns(expected,
                    PdpStatus::state);
        }
    }

    @CsvSource(value = { "NONE, LOADED", "volatile, ERROR" }, nullValues = "NONE")
    @ParameterizedTest(name = "a configuration that names {0} gives the state {1}")
    @DisplayName("a PDP built without attribute repositories accepts a configuration that names no instance and rejects one that names an instance")
    void whenBuiltWithNoRepositoriesThenConfigurationNamingAnInstanceRejected(String attributeRepository,
            PdpState expected) {
        try (val components = PolicyDecisionPointBuilder.withoutDefaults().withNoRepositories().build()) {
            components.pdpVoterSource().loadConfiguration(configurationNaming(attributeRepository));

            assertThat(components.pdpVoterSource().getPdpStatus(DEFAULT_PDP_ID)).get().returns(expected,
                    PdpStatus::state);
        }
    }

    private static PDPConfiguration configurationNaming(String attributeRepository) {
        return new PDPConfiguration(DEFAULT_PDP_ID, "config", CombiningAlgorithm.DEFAULT, Value.EMPTY_OBJECT,
                List.of("policy \"p\" permit"), new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT), Map.of(), Map.of(),
                Set.of(), UnknownProvenance.INSTANCE, null, attributeRepository);
    }

    /** The repository of the instance volatile of a registry. */
    private static AttributeRepository volatileRepositoryOf(AttributeRepositoryRegistry registry) {
        assertThat(registry).isNotNull();
        val lookup = registry.repositoryFor(DEFAULT_PDP_ID, VOLATILE);
        assertThat(lookup).isInstanceOf(Registered.class);
        return ((Registered) lookup).repository();
    }

    /** A closed repository rejects every transaction as closed, an open one applies an empty one. */
    private static boolean repositoryClosed(AttributeRepository repository) {
        val result = new CompletableFuture<PublishResult>();
        repository.publish(Transaction.of(DEFAULT_PDP_ID), result::complete);
        return result.orTimeout(20, SECONDS).join().equals(new Rejected(CLOSED));
    }

    @Test
    @DisplayName("a failed build closes the activated configuration source so its background threads do not leak")
    void whenBuildFailsThenConfigurationSourceIsClosed() {
        val configurationSource  = new TrackingConfigurationSource();
        val nonDeliveringPlugins = new PluginsSource() {
                                     @Override
                                     public void subscribe(Consumer<PluginsBundle> listener) {
                                         // Never delivers, so build() fails.
                                     }

                                     @Override
                                     public void unsubscribe(Consumer<PluginsBundle> listener) {
                                         // no-op
                                     }

                                     @Override
                                     public void close() {
                                         // no-op
                                     }

                                     @Override
                                     public boolean isClosed() {
                                         return false;
                                     }
                                 };
        val builder              = PolicyDecisionPointBuilder.withDefaults()
                .withConfigurationSource(configurationSource).withPluginsSource(nonDeliveringPlugins);

        assertThatThrownBy(builder::build).isInstanceOf(IllegalStateException.class);
        assertThat(configurationSource.isClosed()).isTrue();
    }

    @Test
    @DisplayName("a build that ends with an error closes what it created")
    void whenBuildEndsWithErrorThenConfigurationSourceIsClosed() {
        val failure             = new NoClassDefFoundError("missing");
        val configurationSource = new TrackingConfigurationSource() {
                                    @Override
                                    public void subscribe(Consumer<ConfigurationEvent> listener) {
                                        throw failure;
                                    }
                                };
        val builder             = PolicyDecisionPointBuilder.withDefaults()
                .withConfigurationSource(configurationSource);

        assertThatThrownBy(builder::build).isSameAs(failure);
        assertThat(configurationSource.isClosed()).isTrue();
    }

    @CsvSource({ "0, 3", "5, 1", "-1, 1" })
    @ParameterizedTest(name = "with a function cache size of {0}, three equal calls compute the function {1} time(s)")
    @DisplayName("a function cache size of zero turns the cache of function results off, and a negative size takes the default size")
    void whenFunctionCacheSizeIsZeroThenEachCallComputesTheFunction(int functionCacheSize, int expectedComputations) {
        val library   = new CountingLibrary();
        val broker    = PolicyDecisionPointBuilder.buildFunctionBroker(functionCacheSize, false, List.of(library));
        val function  = broker.resolve(new FullyQualifiedName("counting.same"), 1).orElseThrow();
        val arguments = List.<Value>of(Value.of(1));
        for (var call = 0; call < 3; call++) {
            function.apply(arguments);
        }
        assertThat(library.computations).hasValue(expectedComputations);
    }

    @Test
    @DisplayName("a valid X25519 private secrets decryption key is accepted")
    void whenValidSecretsDecryptionKeyThenAccepted() {
        val key     = SecretSealing.generateRecipientKey();
        val builder = PolicyDecisionPointBuilder.withDefaults().withSecretsDecryptionKey(key);
        assertThat(builder).isNotNull();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidDecryptionKeys")
    @DisplayName("an invalid secrets decryption key is rejected")
    void whenInvalidSecretsDecryptionKeyThenThrows(String description, OctetKeyPair key, String expectedMessage) {
        val builder = PolicyDecisionPointBuilder.withDefaults();
        assertThatThrownBy(() -> builder.withSecretsDecryptionKey(key)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(expectedMessage);
    }

    static Stream<Arguments> invalidDecryptionKeys() throws JOSEException {
        val ed25519    = new OctetKeyPairGenerator(Curve.Ed25519).generate();
        val publicOnly = SecretSealing.generateRecipientKey().toPublicJWK();
        return Stream.of(arguments("null", null, PolicyDecisionPointBuilder.ERROR_DECRYPTION_KEY_MUST_NOT_BE_NULL),
                arguments("non-X25519 curve", ed25519, PolicyDecisionPointBuilder.ERROR_DECRYPTION_KEY_MUST_BE_X25519),
                arguments("public key only", publicOnly,
                        PolicyDecisionPointBuilder.ERROR_DECRYPTION_KEY_MUST_BE_PRIVATE));
    }

    @Test
    @DisplayName("a decryption key rejects a configuration whose secrets are unencrypted by default")
    void whenKeyAndUnencryptedSecretsThenBuildFails() {
        val key     = SecretSealing.generateRecipientKey();
        val builder = PolicyDecisionPointBuilder.withDefaults().withConfiguration(configWithPlaintextSecret())
                .withSecretsDecryptionKey(key);
        assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(SecretsUnsealing.ERROR_UNENCRYPTED_SECRETS);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("duplicateConfigurations")
    @DisplayName("a second initial configuration for the same PDP id is rejected at registration")
    void whenPdpIdAlreadyConfiguredThenSecondRegistrationFails(String description,
            Consumer<PolicyDecisionPointBuilder> first, Consumer<PolicyDecisionPointBuilder> second) {
        val builder = PolicyDecisionPointBuilder.withoutDefaults();
        first.accept(builder);

        assertThatThrownBy(() -> second.accept(builder)).isInstanceOf(IllegalStateException.class).hasMessage(
                PolicyDecisionPointBuilder.ERROR_INITIAL_CONFIGURATION_ALREADY_SET.formatted(DEFAULT_PDP_ID));
    }

    static Stream<Arguments> duplicateConfigurations(@TempDir Path directory) throws IOException {
        val good     = configuration(DEFAULT_PDP_ID, "good", "policy \"allow\" permit");
        val bad      = configuration(DEFAULT_PDP_ID, "bad", "invalid sapl");
        val bundle   = BundleBuilder.create().withCombiningAlgorithm(CombiningAlgorithm.DEFAULT).build();
        val path     = Files.write(directory.resolve("policies.saplbundle"), bundle);
        val security = BundleSecurityPolicy.builder().disableSignatureVerification().build();

        final Consumer<PolicyDecisionPointBuilder> explicit = builder -> builder.withConfiguration(good);
        final Consumer<PolicyDecisionPointBuilder> invalid  = builder -> builder.withConfiguration(bad);
        final Consumer<PolicyDecisionPointBuilder> bytes    = builder -> builder.withBundle(bundle, DEFAULT_PDP_ID,
                security);
        final Consumer<PolicyDecisionPointBuilder> stream   = builder -> builder
                .withBundle(new ByteArrayInputStream(bundle), DEFAULT_PDP_ID, security);
        final Consumer<PolicyDecisionPointBuilder> file     = builder -> builder.withBundle(path, DEFAULT_PDP_ID,
                security);
        final Consumer<PolicyDecisionPointBuilder> policy   = builder -> builder.withPolicy("policy \"one\" permit");
        final Consumer<PolicyDecisionPointBuilder> policies = builder -> builder.withPolicies("policy \"one\" permit",
                "policy \"two\" deny");

        return Stream.of(arguments("valid then invalid", explicit, invalid),
                arguments("same configuration twice", explicit, explicit), arguments("bundle bytes", explicit, bytes),
                arguments("bundle stream", explicit, stream), arguments("bundle path", explicit, file),
                arguments("configuration after bundle", bytes, explicit),
                arguments("policy after configuration", explicit, policy),
                arguments("configuration after policy", policy, explicit),
                arguments("policies after configuration", explicit, policies),
                arguments("configuration after policies", policies, explicit),
                arguments("bundle after policy", policy, bytes), arguments("policies after bundle", file, policies));
    }

    @Test
    @DisplayName("different PDP ids and multiple embedded policies load together")
    void whenInitialPdpIdsDifferThenAllConfigurationsLoad() {
        val builder = PolicyDecisionPointBuilder.withoutDefaults()
                .withConfiguration(configuration("first", "one", "policy \"a\" permit"))
                .withConfiguration(configuration("second", "two", "policy \"b\" deny"))
                .withPolicy("policy \"c\" permit").withPolicies("policy \"d\" deny");

        try (val components = builder.build()) {
            assertThat(components.pdpVoterSource().getAllPdpStatuses())
                    .containsOnlyKeys("first", "second", DEFAULT_PDP_ID)
                    .allSatisfy((id, status) -> assertThat(status.state()).isEqualTo(PdpState.LOADED))
                    .extractingByKey(DEFAULT_PDP_ID).extracting(PdpStatus::documentCount).isEqualTo(2);
        }
    }

    private static PDPConfiguration configuration(String pdpId, String id, String policy) {
        return new PDPConfiguration(pdpId, id, CombiningAlgorithm.DEFAULT, List.of(policy),
                new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
    }

    @Test
    @DisplayName("an initial configuration that fails to compile fails the build fast")
    void whenInitialConfigurationBrokenThenBuildFails() {
        val builder = PolicyDecisionPointBuilder.withDefaults().withPolicy("this is not valid sapl");
        assertThatThrownBy(builder::build).isInstanceOf(PDPConfigurationException.class);
    }

    @Test
    @DisplayName("acceptUnencryptedSecrets allows a configuration whose secrets are unencrypted")
    void whenAcceptUnencryptedThenBuildSucceeds() {
        val key        = SecretSealing.generateRecipientKey();
        val components = PolicyDecisionPointBuilder.withDefaults().withConfiguration(configWithPlaintextSecret())
                .withSecretsDecryptionKey(key).acceptUnencryptedSecrets().build();
        assertThat(components).isNotNull();
        components.close();
    }

    @Test
    @DisplayName("without a decryption key a configuration with sealed secrets fails the build, so a PIP never gets a sealed value")
    void whenNoKeyAndSealedSecretsThenBuildFails() {
        val builder = PolicyDecisionPointBuilder.withDefaults().withConfiguration(configWithSecrets(sealedSecrets()));
        assertThatThrownBy(builder::build).isInstanceOf(SecretSealingException.class);
    }

    @Test
    @DisplayName("without a decryption key a directory with sealed secrets is not loaded")
    void whenNoKeyAndDirectoryWithSealedSecretsThenNotLoaded(@TempDir Path directory) throws IOException {
        Files.writeString(directory.resolve("secrets.sealed.json"), ValueJsonMarshaller.toJsonString(sealedSecrets()));
        Files.writeString(directory.resolve("permit.sapl"), "policy \"permit\" permit");
        try (val components = PolicyDecisionPointBuilder.withDefaults().withDirectorySource(directory).build()) {
            await().atMost(5, SECONDS).untilAsserted(
                    () -> assertThat(components.pdpVoterSource().getPdpStatus(DEFAULT_PDP_ID).map(PdpStatus::state))
                            .hasValue(PdpState.ERROR));
        }
    }

    private static ObjectValue sealedSecrets() {
        return ValueSealer.seal(SecretSealing.generateRecipientKey().toPublicJWK(),
                ObjectValue.builder().put("apiKey", Value.of("PLAINTEXT")).build());
    }

    private static PDPConfiguration configWithSecrets(ObjectValue secrets) {
        return new PDPConfiguration("pdp", "config", CombiningAlgorithm.DEFAULT, List.of(),
                new PdpData(Value.EMPTY_OBJECT, secrets));
    }

    private static PDPConfiguration configWithPlaintextSecret() {
        val secrets = ObjectValue.builder().put("apiKey", Value.of("PLAINTEXT")).build();
        return new PDPConfiguration("pdp", "config", CombiningAlgorithm.DEFAULT, List.of(),
                new PdpData(Value.EMPTY_OBJECT, secrets));
    }

    @FunctionLibrary(name = "counting", description = "A function that counts how often it is computed.")
    public static class CountingLibrary {

        private final AtomicInteger computations = new AtomicInteger();

        @Function(docs = "Returns its argument.")
        public Value same(Value value) {
            computations.incrementAndGet();
            return value;
        }
    }

    private static final class CloseableObserver
            implements DecisionInterceptor, SubscriptionLifecycleListener, AutoCloseable {

        private final AtomicInteger closings = new AtomicInteger();

        @Override
        public void onDecision(TracedDecision decision, Instant timestamp, String subscriptionId,
                AuthorizationSubscription subscription) {
            // Observes nothing.
        }

        @Override
        public void onSubscribe(String subscriptionId, AuthorizationSubscription subscription, String pdpId) {
            // Observes nothing.
        }

        @Override
        public void onUnsubscribe(String subscriptionId) {
            // Observes nothing.
        }

        @Override
        public void close() {
            closings.incrementAndGet();
        }
    }

    private static final class CloseableFunctionBroker implements FunctionBroker, AutoCloseable {

        private final FunctionBroker delegate = new DefaultFunctionBroker();
        private final AtomicInteger  closings = new AtomicInteger();

        @Override
        public void load(Object libraryInstance) {
            delegate.load(libraryInstance);
        }

        @Override
        public Optional<ResolvedFunction> resolve(FullyQualifiedName functionName, int argumentCount) {
            return delegate.resolve(functionName, argumentCount);
        }

        @Override
        public List<Class<?>> getRegisteredLibraries() {
            return delegate.getRegisteredLibraries();
        }

        @Override
        public void close() {
            closings.incrementAndGet();
        }
    }

    private static class TrackingConfigurationSource implements PDPConfigurationSource {

        private boolean closed;

        @Override
        public void subscribe(Consumer<ConfigurationEvent> listener) {
            // Activated but emits nothing.
        }

        @Override
        public void unsubscribe(Consumer<ConfigurationEvent> listener) {
            // no-op
        }

        @Override
        public void close() {
            closed = true;
        }

        @Override
        public boolean isClosed() {
            return closed;
        }
    }
}
