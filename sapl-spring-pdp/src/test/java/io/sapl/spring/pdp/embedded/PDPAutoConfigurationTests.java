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
import io.sapl.attributes.repository.PublishResult;
import io.sapl.attributes.repository.PublishResult.Rejected;
import io.sapl.attributes.repository.Transaction;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver;
import io.sapl.pdp.configuration.AttributeRepositoryNameResolver.Resolution.Refused;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static io.sapl.attributes.repository.PublishResult.Reason.QUEUE_FULL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;

@ExtendWith(MockitoExtension.class)
class PDPAutoConfigurationTests {

    @TempDir
    Path temporaryDirectory;

    @Mock
    private AttributeRepository providedAttributeRepository;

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
                    val repository = context.getBean(AttributeRepository.class);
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

    @Test
    @DisplayName("a pdp.json that names an attribute repository instance is rejected, since the embedded PDP has one attribute repository and no instances")
    void whenPdpJsonNamesAttributeRepositoryThenConfigurationRejected() throws IOException {
        Files.writeString(temporaryDirectory.resolve("pdp.json"), """
                {"algorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE"},
                 "attributeRepository": "redis"}""");

        contextRunner.withPropertyValues("io.sapl.pdp.embedded.pdp-config-type=DIRECTORY",
                "io.sapl.pdp.embedded.policiesPath=" + temporaryDirectory).run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PdpVoterSource.class).getAllPdpStatuses().values())
                            .extracting(PdpStatus::state).containsExactly(PdpState.ERROR);
                });
    }

    @Test
    @DisplayName("a resolver of the application decides which configuration is accepted")
    void whenAttributeRepositoryNameResolverProvidedThenItDecides() {
        contextRunner
                .withBean(AttributeRepositoryNameResolver.class,
                        () -> (pdpId, attributeRepository) -> new Refused("No instance is for this PDP id."))
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies").run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(PdpVoterSource.class).getAllPdpStatuses().values())
                            .extracting(PdpStatus::state).containsExactly(PdpState.ERROR);
                });
    }

    @Test
    @DisplayName("an attribute repository of the application replaces the one in memory")
    void whenAttributeRepositoryProvidedThenItIsTheOnlyOne() {
        contextRunner.withBean(AttributeRepository.class, () -> providedAttributeRepository)
                .withPropertyValues("io.sapl.pdp.embedded.policiesPath=/policies").run(context -> assertThat(context)
                        .hasNotFailed().getBean(AttributeRepository.class).isSameAs(providedAttributeRepository));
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
