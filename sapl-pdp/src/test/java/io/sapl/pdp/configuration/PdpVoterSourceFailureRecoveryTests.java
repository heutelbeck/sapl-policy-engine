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
package io.sapl.pdp.configuration;

import static com.github.valfirst.slf4jtest.LoggingEvent.error;
import static com.github.valfirst.slf4jtest.LoggingEvent.warn;
import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import java.util.stream.Collectors;

import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.compiler.pdp.CompiledPdp;
import io.sapl.functions.DefaultFunctionBroker;
import io.sapl.pdp.MultiplexingBlockingPolicyDecisionPoint;
import io.sapl.pdp.ThreadLocalRandomIdFactory;
import io.sapl.pdp.configuration.PreparationResult.Accepted;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent.ConfigurationError;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent.ConfigurationExpired;
import io.sapl.pdp.plugins.MutablePluginsSource;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.PluginsSource;

import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("Configuration failures preserve a usable status and explain recovery and cleanup")
class PdpVoterSourceFailureRecoveryTests {

    private static final String       PDP_ID  = "orders";
    private static final List<String> PDP_IDS = List.of(PDP_ID, "billing", "shipping");
    private static final Instant      NOW     = Instant.parse("2026-10-31T12:00:00Z");

    @Mock
    private Clock               clock;
    @Mock
    private ExtensionsProcessor host;
    @Mock
    private AttributeBroker     attributeBroker;
    @Mock
    private PluginsSource       pluginSource;

    @AfterEach
    @BeforeEach
    void clearLogs() {
        getTestLogger(PdpVoterSource.class).clear();
        getTestLogger(ConfigurationUpdateQueue.class).clear();
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "Previous configuration: {0}")
    @DisplayName("An unexpected publication failure records rejection and a later retry commits matching extensions")
    void whenLoadThrowsUnexpectedlyThenStatusAndLaterExtensionsMatchPolicies(boolean previous) {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = new IllegalStateException("Configuration data is unavailable.");
        try (val source = source(events)) {
            val commits = new ArrayList<PDPConfiguration>();
            doAnswer(invocation -> {
                commits.add(invocation.getArgument(1, PDPConfiguration.class));
                return null;
            }).when(host).commit(eq(PDP_ID), any(PDPConfiguration.class));
            if (previous) {
                source.loadConfiguration(configuration("active", false));
            }
            val original    = source.getCurrentConfiguration(PDP_ID);
            val replacement = spy(configuration("replacement", true));
            doThrow(failure).doCallRealMethod().when(replacement).data();

            assertThatThrownBy(() -> source.loadConfiguration(replacement)).isSameAs(failure);

            val failedStatus = source.getPdpStatus(PDP_ID);
            val failedVoter  = source.getCurrentConfiguration(PDP_ID);

            events.publish(plugins());

            val recoveredStatus   = source.getPdpStatus(PDP_ID);
            val recoveredDecision = decision(source);
            assertSoftly(softly -> {
                softly.assertThat(failedStatus).hasValueSatisfying(status -> {
                    softly.assertThat(status.state()).isEqualTo(previous ? PdpState.STALE : PdpState.ERROR);
                    softly.assertThat(status.lastFailedLoad()).isEqualTo(NOW);
                    softly.assertThat(status.lastError()).contains("replacement", PDP_ID, "IllegalStateException",
                            failure.getMessage());
                });
                if (previous) {
                    softly.assertThat(failedVoter).containsSame(original.orElseThrow());
                }
                softly.assertThat(recoveredStatus).get().returns(PdpState.LOADED, PdpStatus::state)
                        .returns("replacement", PdpStatus::configurationId);
                softly.assertThat(recoveredDecision).isEqualTo(Decision.DENY);
                softly.assertThat(commits).last().isEqualTo(replacement);
            });
            assertOriginalCause(failure, "replacement", PDP_ID, "IllegalStateException");
        }
    }

    @Test
    @DisplayName("A stack overflow while policies are indexed is a compile failure and the next configuration loads")
    void whenIndexingOverflowsTheStackThenNextConfigurationLoads() throws InterruptedException {
        when(clock.instant()).thenReturn(NOW);
        val events = new MutablePluginsSource(plugins());
        try (val source = source(events)) {
            source.loadConfiguration(configuration("active", false));
            val chain    = IntStream.range(1, 1_000)
                    .mapToObj(i -> "var v%d = v%d && subject.a%d;".formatted(i, i - 1, i))
                    .collect(Collectors.joining("\n"));
            val policies = IntStream.range(0, 30)
                    .mapToObj(i -> "policy \"p%d\" permit var v0 = subject.b%d; %s v999;".formatted(i, i, chain))
                    .toList();
            val deep     = new PDPConfiguration(PDP_ID, "deep", CombiningAlgorithm.DEFAULT, policies,
                    new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));
            val failures = new ArrayList<Throwable>();
            val loader   = new Thread(null, () -> source.loadConfiguration(deep), "small stack", 256 * 1024);
            loader.setUncaughtExceptionHandler((ignored, failure) -> failures.add(failure));
            loader.start();
            loader.join();

            assertThat(failures).isEmpty();
            // Compiled code needs less stack, so the configuration may load.
            assertThat(source.getPdpStatus(PDP_ID)).get().extracting(PdpStatus::state).isIn(PdpState.STALE,
                    PdpState.LOADED);
            source.loadConfiguration(configuration("recovered", true));
            assertThat(decision(source)).isEqualTo(Decision.DENY);
        }
    }

    @Test
    @DisplayName("Unexpected migration failure fails closed and a later plugin update can recover")
    void whenMigrationThrowsUnexpectedlyThenRetiredVoterCannotKeepServing() {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = new IllegalStateException("Configuration data is unavailable.");
        try (val source = source(events)) {
            val active = spy(configuration("active", false));
            source.loadConfiguration(active);
            doThrow(failure).doCallRealMethod().when(active).data();
            val replacement = plugins();

            assertThatCode(() -> events.publish(replacement)).doesNotThrowAnyException();

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state)
                    .satisfies(status -> assertThat(status.lastError()).contains("active", PDP_ID,
                            "IllegalStateException", failure.getMessage()));
            assertThat(decision(source)).isEqualTo(Decision.INDETERMINATE);
            assertOriginalCause(failure, "active", PDP_ID, "IllegalStateException");
            events.publish(plugins());
            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state);
            assertThat(decision(source)).isEqualTo(Decision.PERMIT);
        }
    }

    @ValueSource(booleans = { true, false })
    @ParameterizedTest(name = "Source error before the failed plugin change: {0}")
    @DisplayName("A configuration source error stays visible when a plugin change fails and a later one succeeds")
    void whenPluginChangeFailsAndLaterSucceedsThenSourceErrorStaysVisible(boolean sourceErrorFirst) {
        when(clock.instant()).thenReturn(NOW);
        val events      = new MutablePluginsSource(plugins());
        val sourceError = new ConfigurationError(PDP_ID, "The configuration source is unreachable.");
        try (val source = source(events)) {
            val active = spy(configuration("active", false));
            source.loadConfiguration(active);
            if (sourceErrorFirst) {
                source.handle(sourceError);
            }
            doThrow(new IllegalStateException("Configuration data is unavailable.")).doCallRealMethod().when(active)
                    .data();
            events.publish(plugins());
            if (!sourceErrorFirst) {
                source.handle(sourceError);
            }
            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state);

            events.publish(plugins());

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                    .returns("active", PdpStatus::configurationId).returns(NOW, PdpStatus::lastFailedLoad)
                    .returns(sourceError.reason(), PdpStatus::lastError);
            assertThat(decision(source)).isEqualTo(Decision.PERMIT);
            source.loadConfiguration(configuration("delivered again", true));
            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state)
                    .returns("delivered again", PdpStatus::configurationId).returns(null, PdpStatus::lastError);
        }
    }

    @Test
    @DisplayName("A configuration that goes live after a source error is served as stale and its extensions are committed")
    void whenFirstPluginsArriveAfterSourceErrorThenConfigurationIsServedAsStale() {
        when(clock.instant()).thenReturn(NOW);
        val events      = new MutablePluginsSource();
        val sourceError = new ConfigurationError(PDP_ID, "The configuration source is unreachable.");
        val waiting     = configuration("waiting", false);
        try (val source = source(events)) {
            source.loadConfiguration(waiting);
            source.handle(sourceError);

            events.publish(plugins());

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                    .returns("waiting", PdpStatus::configurationId).returns(sourceError.reason(), PdpStatus::lastError);
            assertThat(decision(source)).isEqualTo(Decision.PERMIT);
            verify(host).commit(PDP_ID, waiting);
        }
    }

    static Stream<String> pdpIds() {
        return PDP_IDS.stream();
    }

    @MethodSource("pdpIds")
    @ParameterizedTest(name = "PDP id failing fatally: {0}")
    @DisplayName("A fatal failure of one PDP id during a plugin change fails only that PDP id closed")
    void whenOnePdpIdFailsFatallyDuringPluginChangeThenOnlyThatPdpIdFailsClosed(String failingPdpId) {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = new NoClassDefFoundError("The plugin class is missing.");
        val failing = spy(configuration(failingPdpId, "active", false));
        try (val source = source(events)) {
            for (val pdpId : PDP_IDS) {
                source.loadConfiguration(pdpId.equals(failingPdpId) ? failing : configuration(pdpId, "active", false));
            }
            doThrow(failure).doCallRealMethod().when(failing).data();
            val replacement = plugins();

            assertThatCode(() -> events.publish(replacement)).doesNotThrowAnyException();

            val detail = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            val reason = PdpVoterSource.ERROR_CONFIGURATION_REJECTED.formatted("active", failingPdpId,
                    PdpVoterSource.ERROR_UNEXPECTED_CONFIGURATION_FAILURE.formatted(detail));
            assertSoftly(softly -> {
                for (val pdpId : PDP_IDS) {
                    val status = source.getPdpStatus(pdpId);
                    if (pdpId.equals(failingPdpId)) {
                        softly.assertThat(status).get().returns(PdpState.ERROR, PdpStatus::state)
                                .returns(NOW, PdpStatus::lastFailedLoad).returns(reason, PdpStatus::lastError);
                        softly.assertThat(decision(source, pdpId)).isEqualTo(Decision.INDETERMINATE);
                    } else {
                        softly.assertThat(status).get().returns(PdpState.LOADED, PdpStatus::state);
                        softly.assertThat(source.getCurrentConfiguration(pdpId)).get().extracting(CompiledPdp::plugins)
                                .isSameAs(replacement);
                        softly.assertThat(decision(source, pdpId)).isEqualTo(Decision.PERMIT);
                    }
                }
                softly.assertThat(getTestLogger(PdpVoterSource.class).getLoggingEvents())
                        .filteredOn(event -> event.getThrowable().isPresent())
                        .containsExactly(error(failure, "{}", reason));
                softly.assertThat(getTestLogger(ConfigurationUpdateQueue.class).getLoggingEvents()).isEmpty();
            });
            events.publish(plugins());
            assertThat(source.getPdpStatus(failingPdpId)).get().returns(PdpState.LOADED, PdpStatus::state);
            assertThat(decision(source, failingPdpId)).isEqualTo(Decision.PERMIT);
        }
    }

    @EnumSource(ClosedOperation.class)
    @ParameterizedTest(name = "Ignored operation: {0}")
    @DisplayName("An operation ignored after close identifies itself in a warning")
    void whenClosedSourceReceivesOperationThenWarningExplainsWhatWasIgnored(ClosedOperation operation) {
        when(clock.instant()).thenReturn(NOW);
        val events = new MutablePluginsSource(plugins());
        try (val source = source(events)) {
            source.loadConfiguration(configuration("active", false));
            source.close();
            getTestLogger(PdpVoterSource.class).clear();

            operation.run(source);

            assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
            assertThat(source.getPdpStatus(PDP_ID)).isEmpty();
            assertThat(getTestLogger(PdpVoterSource.class).getLoggingEvents()).singleElement().satisfies(
                    event -> assertThat(event.getFormattedMessage()).contains("closed", PDP_ID, operation.word));
        }
    }

    @Test
    @Timeout(10)
    @DisplayName("Open decision subscriptions can close silently after their configuration source shuts down")
    void whenDecisionStreamsCloseAfterSourceThenUnsubscribingIsSilentAndIdempotent() throws InterruptedException {
        when(clock.instant()).thenReturn(NOW);
        val events = new MutablePluginsSource(plugins());
        try (val source = source(events)) {
            source.loadConfiguration(configuration("active", false));
            val pdp          = new MultiplexingBlockingPolicyDecisionPoint(source, attributeBroker,
                    new ThreadLocalRandomIdFactory());
            val subscription = AuthorizationSubscription.of("alice", "read", "archive");
            try (val first = pdp.decide(subscription, PDP_ID); val second = pdp.decide(subscription, PDP_ID)) {
                assertThat(first.awaitNext().decision()).isEqualTo(Decision.PERMIT);
                assertThat(second.awaitNext().decision()).isEqualTo(Decision.PERMIT);
                source.close();
                getTestLogger(PdpVoterSource.class).clear();

                first.close();
                second.close();
                source.unsubscribeFromUpdates(PDP_ID, ignored -> {});

                assertThat(getTestLogger(PdpVoterSource.class).getLoggingEvents()).isEmpty();
                assertThat(source.getAllPdpStatuses()).isEmpty();
            }
        }
    }

    @EnumSource(HostOperation.class)
    @ParameterizedTest(name = "Host operation: {0}")
    @DisplayName("Host lifecycle failures retain the original cause and identify the operation")
    void whenHostLifecycleThrowsThenDiagnosticIdentifiesOperationAndCause(HostOperation operation) {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = new IllegalStateException("Host lifecycle failure");
        try (val source = source(events)) {
            val active = configuration("active", false);
            if (operation == HostOperation.COMMIT) {
                doThrow(failure).when(host).commit(PDP_ID, active);
            }
            source.loadConfiguration(active);
            if (operation == HostOperation.REMOVE) {
                doThrow(failure).when(host).remove(PDP_ID);
                source.removeConfigurationForPdp(PDP_ID);
                assertThat(source.getPdpStatus(PDP_ID)).isEmpty();
            } else {
                assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state);
            }

            assertOriginalCause(failure, operation.name().toLowerCase(), PDP_ID, "IllegalStateException");
        }
    }

    @Test
    @DisplayName("A failed extension commit leaves the policies in effect and is named in the status")
    void whenExtensionCommitThrowsThenPoliciesStayInEffectAndStatusNamesTheFailure() {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = new IllegalStateException("The upstream cannot be reached.");
        try (val source = source(events)) {
            val active = configuration("active", false);
            doThrow(failure).when(host).commit(PDP_ID, active);

            source.loadConfiguration(active);

            val detail = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state)
                    .returns("active", PdpStatus::configurationId).returns(NOW, PdpStatus::lastSuccessfulLoad)
                    .returns(NOW, PdpStatus::lastFailedLoad)
                    .returns(PdpVoterSource.ERROR_EXTENSION_COMMIT_FAILED.formatted("active", PDP_ID, detail),
                            PdpStatus::lastError);
            assertThat(decision(source)).isEqualTo(Decision.PERMIT);
        }
    }

    @Test
    @DisplayName("A failed extension commit stays named in the status across plugin changes until the next configuration")
    void whenPluginsChangeAfterFailedExtensionCommitThenStatusNamesTheFailureUntilTheNextConfiguration() {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = new IllegalStateException("The upstream cannot be reached.");
        try (val source = source(events)) {
            val active = configuration("active", false);
            doThrow(failure).when(host).commit(PDP_ID, active);
            source.loadConfiguration(active);

            events.publish(plugins());

            val detail = failure.getClass().getSimpleName() + ": " + failure.getMessage();
            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state)
                    .returns("active", PdpStatus::configurationId).returns(NOW, PdpStatus::lastFailedLoad)
                    .returns(PdpVoterSource.ERROR_EXTENSION_COMMIT_FAILED.formatted("active", PDP_ID, detail),
                            PdpStatus::lastError);

            source.loadConfiguration(configuration("next", true));

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state)
                    .returns("next", PdpStatus::configurationId).returns(null, PdpStatus::lastFailedLoad)
                    .returns(null, PdpStatus::lastError);
        }
    }

    @Test
    @DisplayName("A configuration source error takes the place of a failed extension commit in the status")
    void whenSourceFailsAfterFailedExtensionCommitThenStatusNamesTheSourceError() {
        when(clock.instant()).thenReturn(NOW);
        val events      = new MutablePluginsSource(plugins());
        val sourceError = new ConfigurationError(PDP_ID, "The configuration source is unreachable.");
        try (val source = source(events)) {
            val active = configuration("active", false);
            doThrow(new IllegalStateException("The upstream cannot be reached.")).when(host).commit(PDP_ID, active);
            source.loadConfiguration(active);
            source.handle(sourceError);

            events.publish(plugins());

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                    .returns("active", PdpStatus::configurationId).returns(NOW, PdpStatus::lastFailedLoad)
                    .returns(sourceError.reason(), PdpStatus::lastError);
        }
    }

    @Test
    @DisplayName("A configuration source error stays named when the extension commit of a configuration going live fails")
    void whenExtensionCommitFailsWhileTheSourceReportsAnErrorThenStatusNamesTheSourceError() {
        when(clock.instant()).thenReturn(NOW);
        val events      = new MutablePluginsSource();
        val sourceError = new ConfigurationError(PDP_ID, "The configuration source is unreachable.");
        val waiting     = configuration("waiting", false);
        try (val source = source(events)) {
            doThrow(new IllegalStateException("The upstream cannot be reached.")).when(host).commit(PDP_ID, waiting);
            source.loadConfiguration(waiting);
            source.handle(sourceError);

            events.publish(plugins());

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.STALE, PdpStatus::state)
                    .returns("waiting", PdpStatus::configurationId).returns(sourceError.reason(), PdpStatus::lastError);
        }
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "Assertion failure: {0}")
    @DisplayName("A broken listener cannot prevent activation and its diagnostic retains the failure")
    void whenListenerThrowsThenOtherListenersAndActivationContinue(boolean assertion) {
        when(clock.instant()).thenReturn(NOW);
        val events  = new MutablePluginsSource(plugins());
        val failure = assertion ? new AssertionError("Listener failure")
                : new IllegalStateException("Listener failure");
        try (val source = source(events)) {
            source.subscribeToUpdates(PDP_ID, event -> {
                if (event instanceof PdpUpdateEvent.Voter) {
                    if (failure instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    throw (Error) failure;
                }
            });
            val received = new ArrayList<PdpUpdateEvent>();
            source.subscribeToUpdates(PDP_ID, received::add);
            received.clear();
            val active = configuration("active", false);

            assertThatCode(() -> source.loadConfiguration(active)).doesNotThrowAnyException();

            assertThat(received).singleElement().isInstanceOf(PdpUpdateEvent.Voter.class);
            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.LOADED, PdpStatus::state);
            assertOriginalCause(failure, "listener", "active", PDP_ID, failure.getClass().getSimpleName());
        }
    }

    static Stream<Arguments> pluginSubscriptionFailures() {
        val message = "The plugins source failed during removal.";
        return Stream.of(arguments(new IllegalStateException(), null),
                arguments(new AssertionError(), new IllegalStateException(message)),
                arguments(new IllegalStateException(), new AssertionError(message)),
                arguments(new IllegalStateException(), new LinkageError(message)));
    }

    @MethodSource("pluginSubscriptionFailures")
    @ParameterizedTest(name = "Subscription failure {0}, removal failure {1}")
    @DisplayName("A failed plugin subscription leaves no listener and reports the original failure")
    void whenPluginSubscriptionFailsThenListenerIsRemovedAndOriginalFailureRethrown(Throwable failure,
            @Nullable Throwable removalFailure) {
        val registered = new ArrayList<Consumer<PluginsBundle>>();
        doAnswer(invocation -> {
            registered.add(invocation.getArgument(0));
            throw failure;
        }).when(pluginSource).subscribe(any());
        doAnswer(invocation -> {
            registered.remove(invocation.<Consumer<PluginsBundle>>getArgument(0));
            if (removalFailure != null) {
                throw removalFailure;
            }
            return null;
        }).when(pluginSource).unsubscribe(any());

        assertThatThrownBy(() -> new PdpVoterSource(pluginSource, clock, null)).isSameAs(failure);

        assertThat(registered).isEmpty();
        if (removalFailure != null) {
            val detail = removalFailure.getClass().getSimpleName() + ": " + removalFailure.getMessage();
            assertThat(getTestLogger(PdpVoterSource.class).getLoggingEvents())
                    .containsExactly(warn(removalFailure, PdpVoterSource.WARN_PLUGIN_UNSUBSCRIBE_FAILED, detail));
        }
    }

    @Test
    @DisplayName("Unsubscribe failure cannot prevent closing policies and host resources")
    void whenPluginUnsubscribeThrowsThenSourceStillCleansUp() {
        when(clock.instant()).thenReturn(NOW);
        when(host.prepare(anyString(), any(PDPConfiguration.class))).thenReturn(new Accepted());
        doAnswer(invocation -> {
            invocation.<Consumer<PluginsBundle>>getArgument(0).accept(plugins());
            return null;
        }).when(pluginSource).subscribe(any());
        val failure = new IllegalStateException("Plugin unsubscribe failure");
        doThrow(failure).when(pluginSource).unsubscribe(any());
        try (val source = new PdpVoterSource(pluginSource, clock, host, null)) {
            source.loadConfiguration(configuration("active", false));

            assertThatCode(source::close).doesNotThrowAnyException();

            assertThat(source.getCurrentConfiguration(PDP_ID)).isEmpty();
            assertThat(source.getAllPdpStatuses()).isEmpty();
            verify(host).remove(PDP_ID);
            assertOriginalCause(failure, "unsubscribe", "IllegalStateException");
        }
    }

    @Test
    @DisplayName("A fatal load abort reports discarded work, fails closed and releases the source")
    void whenLoadAbortsWithErrorThenQueuedWorkIsReportedAndDoesNotRun() {
        val events  = new MutablePluginsSource(plugins());
        val armed   = new AtomicBoolean();
        val failure = new AssertionError("Clock failed fatally");
        when(clock.instant()).thenAnswer(ignored -> {
            if (armed.get()) {
                throw failure;
            }
            return NOW;
        });
        try (val source = source(events)) {
            source.loadConfiguration(configuration("active", false));
            val fatal = configuration("fatal", true);
            doAnswer(ignored -> {
                source.loadConfiguration(configuration("discarded", true));
                armed.set(true);
                return new Accepted();
            }).when(host).prepare(PDP_ID, fatal);

            assertThatThrownBy(() -> source.loadConfiguration(fatal)).isSameAs(failure);

            assertThat(source.getPdpStatus(PDP_ID)).get().returns(PdpState.ERROR, PdpStatus::state);
            assertThat(decision(source)).isEqualTo(Decision.INDETERMINATE);
            assertThat(getTestLogger(ConfigurationUpdateQueue.class).getLoggingEvents()).singleElement()
                    .satisfies(event -> {
                        assertThat(event.getFormattedMessage()).contains("fatal", "1").containsIgnoringCase("discard");
                        assertThat(event.getThrowable()).containsSame(failure);
                    });
            armed.set(false);
            source.loadConfiguration(configuration("recovered", false));
            assertThat(source.getPdpStatus(PDP_ID)).get().returns("recovered", PdpStatus::configurationId);
        }
    }

    private PdpVoterSource source(MutablePluginsSource events) {
        when(host.prepare(anyString(), any(PDPConfiguration.class))).thenReturn(new Accepted());
        return new PdpVoterSource(events, clock, host, null);
    }

    private Decision decision(PdpVoterSource source) {
        return decision(source, PDP_ID);
    }

    private Decision decision(PdpVoterSource source, String pdpId) {
        val pdp = new MultiplexingBlockingPolicyDecisionPoint(source, attributeBroker,
                new ThreadLocalRandomIdFactory());
        return pdp.decideOnce(AuthorizationSubscription.of("alice", "read", "archive"), pdpId).decision();
    }

    private static void assertOriginalCause(Throwable failure, String... details) {
        assertThat(getTestLogger(PdpVoterSource.class).getLoggingEvents())
                .filteredOn(event -> event.getThrowable().filter(cause -> cause == failure).isPresent()).singleElement()
                .satisfies(event -> assertThat(event.getFormattedMessage()).contains(details));
    }

    private static PluginsBundle plugins() {
        return new PluginsBundle(new DefaultFunctionBroker());
    }

    private static PDPConfiguration configuration(String id, boolean deny) {
        return configuration(PDP_ID, id, deny);
    }

    private static PDPConfiguration configuration(String pdpId, String id, boolean deny) {
        return new PDPConfiguration(pdpId, id, CombiningAlgorithm.DEFAULT, List.of(deny ? """
                policy "access" deny""" : """
                policy "access" permit"""), new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT))
                .withExtensions(Map.of("upstreams", Value.of(id)), Map.of());
    }

    private enum HostOperation {
        COMMIT,
        REMOVE
    }

    private enum ClosedOperation {
        LOAD("load"),
        REMOVE("remove"),
        EXPIRE("expire"),
        ERROR("error"),
        SUBSCRIBE("subscribe");

        private final String word;

        ClosedOperation(String word) {
            this.word = word;
        }

        private void run(PdpVoterSource source) {
            switch (this) {
            case LOAD      -> source.loadConfiguration(configuration("late", false));
            case REMOVE    -> source.removeConfigurationForPdp(PDP_ID);
            case EXPIRE    -> source.handle(new ConfigurationExpired(PDP_ID, "expired"));
            case ERROR     -> source.handle(new ConfigurationError(PDP_ID, "invalid"));
            case SUBSCRIBE -> source.subscribeToUpdates(PDP_ID, ignored -> {});
            }
        }
    }
}
