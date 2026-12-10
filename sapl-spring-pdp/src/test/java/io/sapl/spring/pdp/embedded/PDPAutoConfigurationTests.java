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
package io.sapl.spring.pdp.embedded;

import io.sapl.api.model.Value;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeOperation.Put;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.extensions.attributerepository.InvalidSettingsException;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.Transaction;
import io.sapl.pdp.configuration.PdpState;
import io.sapl.pdp.configuration.PdpStatus;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.reactive.api.pdp.ReactivePolicyDecisionPoint;
import io.sapl.reactive.pdp.DelegatingReactivePolicyDecisionPoint;
import io.sapl.secrets.SecretSealing;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static io.sapl.spring.pdp.embedded.PDPAutoConfiguration.ATTRIBUTE_REPOSITORIES_PREFIX;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;

@ExtendWith(MockitoExtension.class)
class PDPAutoConfigurationTests {

    private static final String           PDP_ID  = "alpha";
    private static final AttributeAddress ADDRESS = new AttributeAddress(null, "test.a", List.of());

    @TempDir
    Path temporaryDirectory;

    @Mock
    private ReactivePolicyDecisionPoint providedPolicyDecisionPoint;

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withBean(JsonMapper.class, JsonMapper::new)
            .withConfiguration(AutoConfigurations.of(PDPAutoConfiguration.class));

    @Test
    @DisplayName("when context loads then PDP is created")
    void whenContextLoadsThenPDPIsCreated() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies", "io.sapl.pdp.embedded.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(DelegatingReactivePolicyDecisionPoint.class);
                });
    }

    @Test
    @DisplayName("when another PDP is already present then do not load a new one")
    void whenAnotherPDPIsAlreadyPresentThenDoNotLoadANewOne() {
        contextRunner.withBean(ReactivePolicyDecisionPoint.class, () -> providedPolicyDecisionPoint)
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies", "io.sapl.pdp.embedded.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(ReactivePolicyDecisionPoint.class)
                            .doesNotHaveBean(DelegatingReactivePolicyDecisionPoint.class);
                });
    }

    @Test
    @DisplayName("when catalogue key has malformed base64 then startup failure names the offending key id")
    void whenCatalogueKeyHasMalformedBase64ThenStartupFailureNamesTheOffendingKeyId() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies", "io.sapl.pdp.embedded.enabled=true",
                        "io.sapl.pdp.embedded.pdpConfigType=BUNDLES",
                        "io.sapl.pdp.embedded.bundle-security.keys.signing-key=not-valid-base64!!!")
                .run(context -> assertThat(context).hasFailed().getFailure().hasStackTraceContaining(
                        PDPAutoConfiguration.ERROR_FAILED_TO_PARSE_KEY_IN_CATALOGUE.formatted("signing-key")));
    }

    @Test
    @DisplayName("plural recipient key paths produce one validated shared keyring")
    void whenPluralRecipientKeyPathsConfiguredThenOneValidatedKeyringIsShared() throws IOException {
        val previous     = SecretSealing.generateRecipientKey("previous");
        val current      = SecretSealing.generateRecipientKey("current");
        val previousPath = temporaryDirectory.resolve("previous.jwk");
        val currentPath  = temporaryDirectory.resolve("current.jwk");
        Files.writeString(previousPath, previous.toJSONString());
        Files.writeString(currentPath, current.toJSONString());

        contextRunner.withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies",
                "io.sapl.pdp.embedded.enabled=true", "io.sapl.pdp.embedded.secrets.accept-unencrypted=true",
                "io.sapl.pdp.embedded.secrets.private-key-paths[0]=" + currentPath,
                "io.sapl.pdp.embedded.secrets.private-key-paths[1]=" + previousPath).run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(SecretsKeyringConfiguration.class);
                    val configured = context.getBean(SecretsKeyringConfiguration.class);
                    assertThatObject(configured).satisfies(
                            actual -> assertThat(actual.keyIds()).containsExactlyInAnyOrder("current", "previous"),
                            actual -> assertThat(actual.toString()).doesNotContain(current.toJSONString(),
                                    previous.toJSONString()));
                });
    }

    @Test
    @DisplayName("a blank entry in a plural recipient key list fails startup closed")
    void whenPluralRecipientKeyListContainsBlankEntryThenStartupFailsClosed() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies",
                        "io.sapl.pdp.embedded.secrets.private-key-paths[0]= ")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasStackTraceContaining(PDPAutoConfiguration.ERROR_INVALID_SECRETS_KEY_ENTRY));
    }

    @Test
    @DisplayName("rendering secrets properties excludes inline private keys")
    void whenSecretsPropertiesRenderedThenInlinePrivateKeysAreExcluded() {
        val secret     = SecretSealing.generateRecipientKey("recipient").toJSONString();
        val properties = new EmbeddedPDPProperties.SecretsProperties();
        properties.setPrivateKeys(List.of(secret));

        assertThat(properties.toString()).doesNotContain(secret);
    }

    @Test
    @DisplayName("the configured capacity of the attribute repository decides how many transactions may wait")
    void whenAttributeRepositoryCapacityConfiguredThenTransactionsBeyondItAreRejected() {
        contextRunner.withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies",
                "io.sapl.pdp.embedded.attribute-repository.capacity=1").run(context -> {
                    assertThat(context).hasNotFailed();
                    val repository = volatileRepositoryOf(context.getBean(AttributeRepositoryRegistry.class));
                    val address = new AttributeAddress(null, "test.capacity", List.of());
                    val pdpId = "alpha";
                    val transaction = Transaction.of(pdpId, new Put(address, Value.TRUE));
                    val holding = new CountDownLatch(1);
                    val release = new CountDownLatch(1);
                    // The answer runs on the worker of the repository. While it waits, no transaction is applied.
                    repository.subscribe(pdpId, Set.of(address), answer -> {
                        holding.countDown();
                        awaitQuietly(release);
                    });
                    try {
                        assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();
                        val waiting = new CompletableFuture<PublishResult>();
                        val rejected = new CompletableFuture<PublishResult>();
                        repository.publish(transaction, waiting::complete);
                        repository.publish(transaction, rejected::complete);
                        assertThat(rejected).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(new Rejected(QUEUE_FULL));
                        release.countDown();
                        assertThat(waiting).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(PublishResult.APPLIED);
                    } finally {
                        release.countDown();
                    }
                });
    }

    @CsvSource({ "volatile, LOADED", "redis, ERROR" })
    @ParameterizedTest(name = "a pdp.json that names {0} gives the state {1}")
    @DisplayName("without settings the embedded PDP has the attribute repository instance volatile: a pdp.json that names it is accepted, one that names another instance is rejected")
    void whenPdpJsonNamesAttributeRepositoryThenOnlyVolatileIsAccepted(String attributeRepository, PdpState expected)
            throws IOException {
        Files.writeString(temporaryDirectory.resolve("pdp.json"),
                """
                        {"algorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE"}, \
                        "attributeRepository": "%s"}"""
                        .formatted(attributeRepository));

        contextRunner.withPropertyValues("io.sapl.pdp.embedded.pdp-config-type=DIRECTORY",
                "io.sapl.pdp.embedded.policiesPath=" + temporaryDirectory).run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PdpVoterSource.class).getAllPdpStatuses().values())
                            .extracting(PdpStatus::state).containsExactly(expected);
                });
    }

    @Test
    @DisplayName("the settings of the attribute repositories decide which PDP id may use an instance")
    void whenSettingsAllowNoPdpIdThenConfigurationRejected() {
        contextRunner.withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies",
                ATTRIBUTE_REPOSITORIES_PREFIX + ".instances.volatile.pdp-ids.allow=").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PdpVoterSource.class).getAllPdpStatuses().values())
                            .extracting(PdpStatus::state).containsExactly(PdpState.ERROR);
                });
    }

    @Test
    @DisplayName("invalid settings of the attribute repositories fail startup closed")
    void whenSettingsOfAttributeRepositoriesInvalidThenStartupFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies",
                        ATTRIBUTE_REPOSITORIES_PREFIX + ".instances.volatile.type=redis")
                .run(context -> assertThat(context).hasFailed().getFailure()
                        .hasRootCauseInstanceOf(InvalidSettingsException.class));
    }

    @Test
    @DisplayName("an attribute repository registry of the application replaces the one of the settings")
    void whenAttributeRepositoryRegistryProvidedThenItIsTheOnlyOne() {
        try (val provided = AttributeRepositoryRegistry.builder().build()) {
            contextRunner.withBean(AttributeRepositoryRegistry.class, () -> provided)
                    .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies")
                    .run(context -> assertThat(context).hasNotFailed().getBean(AttributeRepositoryRegistry.class)
                            .isSameAs(provided));
        }
    }

    @Test
    @DisplayName("the attribute repositories of the settings are closed when the context closes")
    void whenContextClosesThenAttributeRepositoriesClosed() {
        val seen = new AtomicReference<AttributeRepository>();

        contextRunner.withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies").run(context -> {
            assertThat(context).hasNotFailed();
            seen.set(volatileRepositoryOf(context.getBean(AttributeRepositoryRegistry.class)));
            assertThat(answerOf(seen.get())).isEqualTo(AttributeValue.ABSENT);
        });

        assertThat(answerOf(seen.get())).isInstanceOf(Unavailable.class);
    }

    @Test
    @DisplayName("the attribute repositories of the settings are closed when the start fails after they were built")
    void whenStartFailsThenAttributeRepositoriesClosed() {
        val seen = new AtomicReference<AttributeRepository>();

        contextRunner.withBean(AtomicReference.class, () -> seen).withUserConfiguration(FailsAfterTheRegistry.class)
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies")
                .run(context -> assertThat(context).hasFailed());

        // The start failed before the attribute broker registered its listener, and a repository answers
        // only one that has a listener.
        seen.get().registerListener((pdpId, changes) -> {});

        assertThat(answerOf(seen.get())).isInstanceOf(Unavailable.class);
    }

    /** A bean of an application that fails once the attribute repositories are built. */
    static class FailsAfterTheRegistry {

        @Bean
        String failing(AttributeRepositoryRegistry registry, AtomicReference<AttributeRepository> seen) {
            seen.set(volatileRepositoryOf(registry));
            throw new IllegalStateException();
        }
    }

    private static AttributeRepository volatileRepositoryOf(AttributeRepositoryRegistry registry) {
        return ((Registered) registry.repositoryFor(PDP_ID, VOLATILE)).repository();
    }

    /** The value the repository tells for an address, unavailable once it is closed. */
    private static AttributeValue answerOf(AttributeRepository repository) {
        val answer = new CompletableFuture<Map<AttributeAddress, AttributeValue>>();
        repository.subscribe(PDP_ID, Set.of(ADDRESS), answer::complete);
        return answer.orTimeout(20, TimeUnit.SECONDS).join().get(ADDRESS);
    }

    @Test
    @DisplayName("an attribute repository capacity below one fails startup closed")
    void whenAttributeRepositoryCapacityBelowOneThenStartupFails() {
        contextRunner
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies",
                        "io.sapl.pdp.embedded.attribute-repository.capacity=0")
                .run(context -> assertThat(context).hasFailed());
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

}
