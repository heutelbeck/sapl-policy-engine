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
package io.sapl.test;

import lombok.val;
import tools.jackson.databind.json.JsonMapper;
import io.sapl.api.model.Value;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision.ABSTAIN;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling.PROPAGATE;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode.PRIORITY_DENY;
import static io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode.PRIORITY_PERMIT;

import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static io.sapl.test.Matchers.any;
import static io.sapl.test.Matchers.args;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

/**
 * Tests for SaplTestFixture API validation and configuration methods.
 * <p>
 * Note: These tests focus on API validation rather than actual policy
 * evaluation
 * due to dependencies required for the SAPL compiler in test contexts.
 */
@DisplayName("SaplTestFixture tests")
class SaplTestFixtureTests {

    private static final String PERMIT_ALL_POLICY = "policy \"permit-all\" permit";
    private static final String DENY_ALL_POLICY   = "policy \"deny-all\" deny";

    private static final String POLICY_REQUIRING_PENDING_ATTRIBUTE = """
            policy "requires-pending"
            permit
                <test.pending> == "ready";
            """;

    @Test
    @DisplayName("when create single test then fixture is not null")
    void whenCreateSingleTestThenFixtureIsNotNull() {
        var fixture = SaplTestFixture.createSingleTest();
        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when create integration test then fixture is not null")
    void whenCreateIntegrationTestThenFixtureIsNotNull() {
        var fixture = SaplTestFixture.createIntegrationTest();
        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when create single test then brokers are initialized")
    void whenCreateSingleTestThenBrokersAreInitialized() {
        var fixture = SaplTestFixture.createSingleTest();

        assertThat(fixture.getMockingFunctionBroker()).isNotNull();
        assertThat(fixture.getMockingAttributeBroker()).isNotNull();
    }

    @Test
    @DisplayName("when adding second policy in single mode then throws exception")
    void whenAddingSecondPolicyInSingleModeThenThrowsException() {
        var fixture = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY);

        assertThatThrownBy(() -> fixture.withPolicy(DENY_ALL_POLICY)).isInstanceOf(IllegalStateException.class)
                .hasMessage(SaplTestFixture.ERROR_SINGLE_TEST_ONLY_ONE_POLICY);
    }

    @ParameterizedTest(name = "{0} not allowed in single test mode")
    @MethodSource("singleModeDisallowedOperations")
    @DisplayName("when using integration only method in single mode then throws exception")
    void whenUsingIntegrationOnlyMethodInSingleModeThenThrowsException(String methodName,
            Consumer<SaplTestFixture> operation) {
        var fixture = SaplTestFixture.createSingleTest();

        assertThatThrownBy(() -> operation.accept(fixture)).isInstanceOf(IllegalStateException.class);
    }

    static Stream<Arguments> singleModeDisallowedOperations() {
        val securityPolicy = BundleSecurityPolicy.builder().disableSignatureVerification().build();
        return Stream.of(
                arguments("withCombiningAlgorithm",
                        (Consumer<SaplTestFixture>) f -> f
                                .withCombiningAlgorithm(new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE))),
                arguments("withConfigurationFromDirectory",
                        (Consumer<SaplTestFixture>) f -> f.withConfigurationFromDirectory("/some/path")),
                arguments("withConfigFile", (Consumer<SaplTestFixture>) f -> f.withConfigFile("/some/pdp.json")),
                arguments("withConfigFileFromResource",
                        (Consumer<SaplTestFixture>) f -> f.withConfigFileFromResource("/some/pdp.json")),
                arguments("withBundle", (Consumer<SaplTestFixture>) f -> f.withBundle("/some/bundle.saplbundle")),
                arguments("withBundleFromResource",
                        (Consumer<SaplTestFixture>) f -> f.withBundleFromResource("/some/bundle.saplbundle")),
                arguments("withVerifiedBundle",
                        (Consumer<SaplTestFixture>) f -> f.withVerifiedBundle("/some/bundle.saplbundle",
                                securityPolicy)),
                arguments("withConfigurationFromResources",
                        (Consumer<SaplTestFixture>) f -> f.withConfigurationFromResources("/policies")));
    }

    @Test
    @DisplayName("when adding multiple policies in integration mode then succeeds")
    void whenAddingMultiplePoliciesInIntegrationModeThenSucceeds() {
        var fixture = SaplTestFixture.createIntegrationTest().withPolicy(PERMIT_ALL_POLICY).withPolicy(DENY_ALL_POLICY)
                .withCombiningAlgorithm(new CombiningAlgorithm(PRIORITY_DENY, ABSTAIN, PROPAGATE));

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when adding duplicate variable then override succeeds")
    void whenAddingDuplicateVariableThenOverrideSucceeds() {
        var fixture = SaplTestFixture.createSingleTest().givenVariable("testVar", Value.of("value1"))
                .givenVariable("testVar", Value.of("value2")).withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when adding multiple variables then succeeds")
    void whenAddingMultipleVariablesThenSucceeds() {
        var fixture = SaplTestFixture.createSingleTest().givenVariable("var1", Value.of("value1"))
                .givenVariable("var2", Value.of("value2")).withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @ParameterizedTest(name = "reserved variable name ''{0}'' throws exception")
    @ValueSource(strings = { "subject", "action", "resource", "environment" })
    @DisplayName("when adding reserved variable name then throws exception")
    void whenAddingReservedVariableNameThenThrowsException(String reservedName) {
        var fixture = SaplTestFixture.createSingleTest();
        val value   = Value.of("test");

        assertThatThrownBy(() -> fixture.givenVariable(reservedName, value))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("when mocking function then mock is registered")
    void whenMockingFunctionThenMockIsRegistered() {
        var fixture = SaplTestFixture.createSingleTest().givenFunction("time.dayOfWeek", args(), Value.of("MONDAY"));

        assertThat(fixture.getMockingFunctionBroker().hasMock("time.dayOfWeek")).isTrue();
    }

    @Test
    @DisplayName("when mocking function with sequence then mock is registered")
    void whenMockingFunctionWithSequenceThenMockIsRegistered() {
        var fixture = SaplTestFixture.createSingleTest().givenFunction("counter.next", args(), Value.of(1), Value.of(2),
                Value.of(3));

        assertThat(fixture.getMockingFunctionBroker().hasMock("counter.next")).isTrue();
    }

    @Test
    @DisplayName("when mocking environment attribute with initial value then mock is registered")
    void whenMockingEnvironmentAttributeWithInitialValueThenMockIsRegistered() {
        var fixture = SaplTestFixture.createSingleTest().givenEnvironmentAttribute("timeMock", "time.now", args(),
                Value.of("2025-01-06T10:00:00Z"));

        assertThat(fixture.getMockingAttributeBroker().hasMock("timeMock")).isTrue();
    }

    @Test
    @DisplayName("when mocking environment attribute without initial value then mock is registered")
    void whenMockingEnvironmentAttributeWithoutInitialValueThenMockIsRegistered() {
        var fixture = SaplTestFixture.createSingleTest().givenEnvironmentAttribute("timeMock", "time.now", args());

        assertThat(fixture.getMockingAttributeBroker().hasMock("timeMock")).isTrue();
    }

    @Test
    @DisplayName("when mocking attribute with initial value then mock is registered")
    void whenMockingAttributeWithInitialValueThenMockIsRegistered() {
        var fixture = SaplTestFixture.createSingleTest().givenAttribute("userRoleMock", "user.role", any(), args(),
                Value.of("admin"));

        assertThat(fixture.getMockingAttributeBroker().hasMock("userRoleMock")).isTrue();
    }

    @Test
    @DisplayName("when mocking attribute without initial value then mock is registered")
    void whenMockingAttributeWithoutInitialValueThenMockIsRegistered() {
        var fixture = SaplTestFixture.createSingleTest().givenAttribute("userRoleMock", "user.role", any(), args());

        assertThat(fixture.getMockingAttributeBroker().hasMock("userRoleMock")).isTrue();
    }

    @Test
    @DisplayName("when chaining configuration methods then all are applied")
    void whenChainingConfigurationMethodsThenAllAreApplied() {
        var fixture = SaplTestFixture.createIntegrationTest().withPolicy(PERMIT_ALL_POLICY).withPolicy(DENY_ALL_POLICY)
                .withCombiningAlgorithm(new CombiningAlgorithm(PRIORITY_PERMIT, ABSTAIN, PROPAGATE))
                .givenVariable("maxRetries", Value.of(5)).givenFunction("time.dayOfWeek", args(), Value.of("MONDAY"))
                .givenEnvironmentAttribute("currentTemp", "env.temperature", args(), Value.of(25));

        assertThat(fixture.getMockingFunctionBroker().hasMock("time.dayOfWeek")).isTrue();
        assertThat(fixture.getMockingAttributeBroker().hasMock("currentTemp")).isTrue();
    }

    @Test
    @DisplayName("when reading policy from non existent file then throws exception")
    void whenReadingPolicyFromNonExistentFileThenThrowsException() {
        var fixture = SaplTestFixture.createSingleTest();

        val path = "/non/existent/path.sapl";

        assertThatThrownBy(() -> fixture.withPolicyFromFile(path)).isInstanceOf(RuntimeException.class)
                .hasMessage(SaplTestFixture.ERROR_FAILED_READ_POLICY_FILE.formatted(path));
    }

    @Test
    @DisplayName("when reading policy from non existent resource then throws exception")
    void whenReadingPolicyFromNonExistentResourceThenThrowsException() {
        var fixture = SaplTestFixture.createSingleTest();

        val path = "/non/existent/resource.sapl";

        assertThatThrownBy(() -> fixture.withPolicyFromResource(path)).isInstanceOf(RuntimeException.class)
                .hasMessage(SaplTestFixture.ERROR_RESOURCE_NOT_FOUND.formatted(path));
    }

    @Test
    @DisplayName("when reading bundle from non existent resource then throws exception")
    void whenReadingBundleFromNonExistentResourceThenThrowsException() {
        var fixture = SaplTestFixture.createIntegrationTest();

        val path = "/non/existent/bundle.saplbundle";

        assertThatThrownBy(() -> fixture.withBundleFromResource(path)).isInstanceOf(RuntimeException.class)
                .hasMessage(SaplTestFixture.ERROR_BUNDLE_RESOURCE_NOT_FOUND.formatted(path));
    }

    @Test
    @DisplayName("when setting json mapper then returns fixture for chaining")
    void whenSettingJsonMapperThenReturnsFixtureForChaining() {
        val jsonMapper = JsonMapper.builder().build();

        var fixture = SaplTestFixture.createSingleTest().withJsonMapper(jsonMapper).withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when setting clock then returns fixture for chaining")
    void whenSettingClockThenReturnsFixtureForChaining() {
        val fixedClock = Clock.fixed(Instant.parse("2025-01-06T10:00:00Z"), ZoneOffset.UTC);

        var fixture = SaplTestFixture.createSingleTest().withClock(fixedClock).withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when setting json mapper and clock then both can be chained")
    void whenSettingJsonMapperAndClockThenBothCanBeChained() {
        val jsonMapper = JsonMapper.builder().build();
        val fixedClock = Clock.fixed(Instant.parse("2025-01-06T10:00:00Z"), ZoneOffset.UTC);

        var fixture = SaplTestFixture.createSingleTest().withJsonMapper(jsonMapper).withClock(fixedClock)
                .withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when adding function library then returns fixture for chaining")
    void whenAddingFunctionLibraryThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withFunctionLibrary(new Object())
                .withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when adding policy information point then returns fixture for chaining")
    void whenAddingPolicyInformationPointThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withPolicyInformationPoint(new Object())
                .withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when chaining all configuration options then succeeds")
    void whenChainingAllConfigurationOptionsThenSucceeds() {
        val jsonMapper = JsonMapper.builder().build();
        val fixedClock = Clock.fixed(Instant.parse("2025-01-06T10:00:00Z"), ZoneOffset.UTC);

        var fixture = SaplTestFixture.createSingleTest().withJsonMapper(jsonMapper).withClock(fixedClock)
                .withFunctionLibrary(new Object()).withPolicyInformationPoint(new Object())
                .withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when setting test identifier then returns fixture for chaining")
    void whenSettingTestIdentifierThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withTestIdentifier("my-test-id").withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when setting coverage output then returns fixture for chaining")
    void whenSettingCoverageOutputThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withCoverageOutput(Path.of("target/coverage"))
                .withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when disabling coverage file write then returns fixture for chaining")
    void whenDisablingCoverageFileWriteThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withCoverageFileWriteDisabled().withPolicy(PERMIT_ALL_POLICY);
        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when adding default function libraries then returns fixture for chaining")
    void whenAddingDefaultFunctionLibrariesThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withDefaultFunctionLibraries().withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("when setting custom brokers then returns fixture for chaining")
    void whenSettingCustomBrokersThenReturnsFixtureForChaining() {
        var fixture = SaplTestFixture.createSingleTest().withFunctionBroker(new MockingFunctionBroker())
                .withAttributeBroker(new MockingAttributeBroker()).withPolicy(PERMIT_ALL_POLICY);

        assertThat(fixture).isNotNull();
    }

    @Test
    @DisplayName("verify() throws when the expected decision never arrives within the timeout")
    void whenExpectedDecisionNeverArrivesWithinTimeoutThenVerifyThrows() {
        val decisionResult = SaplTestFixture.createSingleTest().withPolicy(POLICY_REQUIRING_PENDING_ATTRIBUTE)
                .givenEnvironmentAttribute("pending", "test.pending", args())
                .whenDecide(AuthorizationSubscription.of("willi", "read", "something")).expectPermit();

        val timeout = Duration.ofMillis(200);
        assertThatThrownBy(() -> decisionResult.verify(timeout)).isInstanceOf(AssertionError.class);
    }

    @Test
    @DisplayName("emit on an unknown mockId fails the test loudly so discarded-result callers do not stay green")
    void whenEmittingToUnknownMockIdThenVerifyThrowsAssertionError() {
        val decisionResult = SaplTestFixture.createSingleTest().withPolicy(PERMIT_ALL_POLICY)
                .givenEnvironmentAttribute("known", "test.pending", args())
                .whenDecide(AuthorizationSubscription.of("willi", "read", "something"))
                .thenEmit("typo-not-a-real-mock", Value.of("ready"));

        val timeout = Duration.ofMillis(200);
        assertThatThrownBy(() -> decisionResult.verify(timeout)).isInstanceOf(AssertionError.class);
    }

    @Nested
    @DisplayName("policy name recovery for coverage reporting")
    class PolicyNameRecovery {

        private String extractPolicyName(String policySource) throws Exception {
            val    fixture = SaplTestFixture.createSingleTest();
            Method method  = SaplTestFixture.class.getDeclaredMethod("extractPolicyName", String.class);
            method.setAccessible(true);
            return (String) method.invoke(fixture, policySource);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("documentShapes")
        @DisplayName("documents that begin with imports or schemas still expose their name")
        void whenDocumentBeginsWithLeadingStatementsThenPolicyNameIsRecovered(String shape, String document,
                String expectedName) throws Exception {
            assertThat(extractPolicyName(document)).isEqualTo(expectedName);
        }

        static Stream<Arguments> documentShapes() {
            val policyAfterImport          = """
                    import filter.blacken
                    policy "show account"
                    permit
                    transform resource |- { @.cardNumber : blacken(4) }
                    """;
            val policyAfterSchema          = """
                    subject enforced schema { "type": "object" }
                    policy "schema-guarded"
                    permit
                    """;
            val policyAfterImportAndSchema = """
                    import time.now as currentTime
                    subject enforced schema { "type": "object" }
                    policy "imports-and-schemas"
                    permit
                    """;
            val setAfterImport             = """
                    import filter.blacken
                    set "account policies"
                    deny-overrides
                    policy "first"
                    permit
                    """;
            val plainPolicy                = """
                    policy "plain"
                    permit
                    """;
            return Stream.of(arguments("policy after import", policyAfterImport, "show account"),
                    arguments("policy after schema", policyAfterSchema, "schema-guarded"),
                    arguments("policy after import and schema", policyAfterImportAndSchema, "imports-and-schemas"),
                    arguments("set after import", setAfterImport, "account policies"),
                    arguments("plain policy without leading statements", plainPolicy, "plain"));
        }
    }
}
