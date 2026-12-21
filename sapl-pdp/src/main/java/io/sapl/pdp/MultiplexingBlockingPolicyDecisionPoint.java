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

import io.sapl.api.attributes.AttributeFinderInvocation;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Function;

import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.AttributeDependencies;
import io.sapl.api.model.CapturedHeadValues;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.EvaluationContext;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.DecisionInterceptor;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.IdentifiableAuthorizationSubscription;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.api.pdp.SubscriptionLifecycleListener;
import io.sapl.api.pdp.TracedDecision;
import io.sapl.api.stream.EngineThreads;
import io.sapl.api.stream.LatestSlotStream;
import io.sapl.api.stream.QueueStream;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import io.sapl.ast.Outcome;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.EvaluationLoop;

import io.sapl.compiler.document.PureVoter;
import io.sapl.compiler.document.StreamVoter;
import io.sapl.compiler.document.TracedVote;
import io.sapl.compiler.document.Vote;
import io.sapl.compiler.document.VoteResult;
import io.sapl.compiler.document.VoteWithCoverage;
import io.sapl.compiler.document.Voter;
import io.sapl.compiler.document.Voters;
import io.sapl.compiler.pdp.CompiledPdp;
import io.sapl.compiler.pdp.PdpVoterMetadata;
import io.sapl.pdp.configuration.PdpUpdateEvent;
import io.sapl.pdp.configuration.PdpVoterSource;
import io.sapl.util.RateLimitedLogger;

import io.sapl.compiler.document.VoteResultWithCoverage;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import org.jspecify.annotations.Nullable;

/**
 * Reactor-free policy decision point implementing
 * {@link StreamingPolicyDecisionPoint}. Drives the compiled PDP voter
 * and the engine-internal coverage voter against a per-evaluation
 * {@link AttributeBroker} subscription, exposing
 * decisions through the SAPL {@link Stream} primitive. Consumers block on each
 * {@link Stream#awaitNext()} call.
 * <p>
 * Registered {@link DecisionInterceptor}s observe each decision the PDP
 * publishes. Registered
 * {@link SubscriptionLifecycleListener}s receive one {@code onSubscribe} call
 * when each subscription stream begins and
 * one {@code onUnsubscribe} call when it ends.
 */
@Slf4j
public final class MultiplexingBlockingPolicyDecisionPoint implements StreamingPolicyDecisionPoint {

    static final String ERROR_DECISION_STREAM_FAILED     = "The decision stream failed.";
    static final String ERROR_EVALUATOR_THREW            = "Voter evaluation failed.";
    static final String ERROR_INTERRUPTED                = "Voter evaluation interrupted.";
    static final String ERROR_NO_PDP_CONFIGURATION       = "No PDP configuration found for pdpId '%s'.";
    static final String ERROR_UNEXPECTED_EVALUATION      = "Unexpected error during decision evaluation, returning INDETERMINATE.";
    static final String ERROR_VOTER_PRODUCED_NO_DECISION = "Voter produced no decision.";

    static final String WARN_DECISION_STREAM_FAILED = "The decision stream of subscription {} failed and gives INDETERMINATE: {}";
    static final String WARN_INTERCEPTOR_OVERFLOWED = "The decision interceptor {} overflowed the stack on the decision of subscription {}. A value nested too deeply by a PIP or a function is the most likely cause. The subscription gets INDETERMINATE.";
    static final String WARN_LISTENER_OVERFLOWED    = "The lifecycle listener {} overflowed the stack on subscription {} and was isolated from authorization.";
    static final String WARN_LISTENER_THREW         = "Observability listener {} threw and was isolated from authorization. Further failures from this class are suppressed.";

    private static final Duration FAILURE_LOG_INTERVAL = Duration.ofSeconds(10);

    private static final Set<String>       warnedListenerClasses    = ConcurrentHashMap.newKeySet();
    private static final RateLimitedLogger observerOverflowLog      = new RateLimitedLogger(log, FAILURE_LOG_INTERVAL);
    private static final RateLimitedLogger decisionStreamFailureLog = new RateLimitedLogger(log, FAILURE_LOG_INTERVAL);

    private final PdpVoterSource  pdpConfigurationSource;
    private final AttributeBroker attributeBroker;
    private final IdFactory       idFactory;
    private final InstantSource   timestampSource;

    /**
     * Creates a PDP that stamps its decisions with the time of the system clock
     * in UTC.
     *
     * @param pdpConfigurationSource the source of the compiled PDP
     * configurations
     * @param attributeBroker the broker that provides the attributes
     * @param idFactory the factory of the subscription ids
     */
    public MultiplexingBlockingPolicyDecisionPoint(PdpVoterSource pdpConfigurationSource,
            AttributeBroker attributeBroker,
            IdFactory idFactory) {
        this(pdpConfigurationSource, attributeBroker, idFactory, Clock.systemUTC());
    }

    /**
     * Creates a PDP.
     *
     * @param pdpConfigurationSource the source of the compiled PDP
     * configurations
     * @param attributeBroker the broker that provides the attributes
     * @param idFactory the factory of the subscription ids
     * @param timestampSource the source of the timestamps of the decisions
     */
    public MultiplexingBlockingPolicyDecisionPoint(PdpVoterSource pdpConfigurationSource,
            AttributeBroker attributeBroker,
            IdFactory idFactory,
            InstantSource timestampSource) {
        this.pdpConfigurationSource = pdpConfigurationSource;
        this.attributeBroker        = attributeBroker;
        this.idFactory              = idFactory;
        this.timestampSource        = timestampSource;
    }

    private List<DecisionInterceptor> decisionInterceptors() {
        val plugins = pdpConfigurationSource.getPlugins();
        return plugins == null ? List.of() : plugins.decisionInterceptors();
    }

    private List<SubscriptionLifecycleListener> lifecycleListeners() {
        val plugins = pdpConfigurationSource.getPlugins();
        return plugins == null ? List.of() : plugins.lifecycleListeners();
    }

    private boolean hasDecisionInterceptors() {
        return !decisionInterceptors().isEmpty();
    }

    @Override
    public AuthorizationDecision decideOnce(AuthorizationSubscription sub, String pdpId) {
        val subscriptionId = idFactory.newRandom();
        notifyOnSubscribe(lifecycleListeners(), subscriptionId, sub, pdpId);
        try {
            val result       = this.<TracedDecision>firstResult(pdpId,
                    pdp -> voteWithoutAttributeDependencies(pdp, sub, subscriptionId),
                    maybePdp -> hasDecisionInterceptors() ? evaluateTracedVotes(maybePdp, sub, subscriptionId, pdpId)
                            : evaluateVotes(maybePdp, sub, subscriptionId, pdpId),
                    () -> noConfigurationVote(pdpId), pdp -> errorVote(pdp, ERROR_INTERRUPTED));
            val interceptors = decisionInterceptors();
            if (interceptors.isEmpty()) {
                return result.authorizationDecision();
            }
            val timestamp = result instanceof TracedVote traced ? traced.timestamp() : timestampSource.instant();
            val decision  = result instanceof Vote vote ? TracedVote.of(vote, timestamp) : result;
            return dispatchDecisionObservers(interceptors, decision, timestamp, subscriptionId, sub);
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return AuthorizationDecision.INDETERMINATE;
        } finally {
            notifyOnUnsubscribe(lifecycleListeners(), subscriptionId);
        }
    }

    /**
     * Answers a request for one result. If the PDP decides without attribute
     * dependencies, the result is returned at once on the calling thread.
     * Otherwise the request is the first result of the stream a streaming
     * request gets, so it waits for attributes and follows a change of the PDP
     * configuration in the same way.
     *
     * @param <T> the result
     * @param pdpId the id of the PDP to ask
     * @param withoutAttributeDependencies the result of the PDP if it needs
     * no attribute, otherwise null
     * @param results the stream of results of a streaming request
     * @param noConfiguration the result when the PDP id has no PDP
     * @param interrupted the result when the calling thread is interrupted
     * while it waits
     * @return the result
     */
    private <T> T firstResult(String pdpId, Function<CompiledPdp, @Nullable T> withoutAttributeDependencies,
            Function<Optional<CompiledPdp>, Stream<? extends T>> results, Supplier<T> noConfiguration,
            Function<CompiledPdp, T> interrupted) {
        val maybePdp = pdpConfigurationSource.getCurrentConfiguration(pdpId);
        if (maybePdp.isEmpty()) {
            return noConfiguration.get();
        }
        val pdp       = maybePdp.get();
        val immediate = withoutAttributeDependencies.apply(pdp);
        if (immediate != null) {
            return immediate;
        }
        try (val following = rewireOnConfigChange(pdpId, results)) {
            val first = following.awaitNext();
            return first == null ? interrupted.apply(pdp) : first;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return interrupted.apply(pdp);
        }
    }

    /**
     * The vote of the initial evaluation if it settles the request: it is a
     * decision, or it has no attribute dependencies that could still lead to
     * one.
     *
     * @return the vote, or null if the PDP has to wait for attributes
     */
    private @Nullable Vote voteWithoutAttributeDependencies(CompiledPdp pdp, AuthorizationSubscription sub,
            String subscriptionId) {
        val initial = EvaluationLoop
                .guardingTheStack(() -> evaluateVoter(pdp.voter(), evaluationContext(pdp, sub, subscriptionId)));
        if (initial.vote() != null) {
            return initial.vote();
        }
        return initial.attributeDependencies().isEmpty() ? errorVote(pdp, ERROR_VOTER_PRODUCED_NO_DECISION) : null;
    }

    private Stream<Vote> evaluateVotes(Optional<CompiledPdp> maybePdp, AuthorizationSubscription sub,
            String subscriptionId, String pdpId) {
        return maybePdp.map(pdp -> voteStream(pdp, sub, subscriptionId))
                .orElseGet(() -> singleton(noConfigurationVote(pdpId)));
    }

    @Override
    public Stream<AuthorizationDecision> decide(AuthorizationSubscription sub, String pdpId) {
        val subscriptionId = idFactory.newRandom();
        notifyOnSubscribe(lifecycleListeners(), subscriptionId, sub, pdpId);
        val source = rewireOnConfigChange(pdpId,
                maybePdp -> hasDecisionInterceptors() ? evaluateDecisionsTraced(maybePdp, sub, subscriptionId, pdpId)
                        : evaluateDecisions(maybePdp, sub, subscriptionId, pdpId));
        return Streams.distinctUntilChanged(withUnsubscribeNotification(source, subscriptionId),
                failure -> decisionStreamFailed(subscriptionId, failure, AuthorizationDecision.INDETERMINATE));
    }

    private Stream<AuthorizationDecision> evaluateDecisions(Optional<CompiledPdp> maybePdp,
            AuthorizationSubscription sub, String subscriptionId, String pdpId) {
        try {
            return mapStream(evaluateVotes(maybePdp, sub, subscriptionId, pdpId), Vote::authorizationDecision);
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return singleton(AuthorizationDecision.INDETERMINATE);
        }
    }

    private Stream<AuthorizationDecision> evaluateDecisionsTraced(Optional<CompiledPdp> maybePdp,
            AuthorizationSubscription sub, String subscriptionId, String pdpId) {
        try {
            val tracedSource = maybePdp.map(pdp -> tracedVoteStream(pdp, sub, subscriptionId))
                    .orElseGet(() -> singleton(tracedNoConfiguration(pdpId, timestampSource)));
            return mapStream(tracedSource,
                    tv -> dispatchDecisionObservers(decisionInterceptors(), tv, tv.timestamp(), subscriptionId, sub));
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return singleton(AuthorizationDecision.INDETERMINATE);
        }
    }

    private <T> Stream<T> rewireOnConfigChange(String pdpId,
            Function<Optional<CompiledPdp>, Stream<? extends T>> innerFactory) {
        val out = new LatestSlotStream<T>();
        switchOnConfig(pdpId, out::put, out::onClose, innerFactory);
        return out;
    }

    private <T> Stream<T> rewireOnConfigChangeBuffered(String pdpId,
            Function<Optional<CompiledPdp>, Stream<? extends T>> innerFactory) {
        val out = new QueueStream<T>();
        switchOnConfig(pdpId, out::put, out::onClose, innerFactory);
        return out;
    }

    @Override
    public Stream<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription multiSubscription,
            String pdpId) {
        if (!multiSubscription.hasSubscriptions()) {
            return singleton(IdentifiableAuthorizationDecision.INDETERMINATE);
        }
        val previous = new AtomicReference<MultiAuthorizationDecision>();
        val source   = decideAll(multiSubscription, pdpId);
        return identifiableChangeStream(source, previous);
    }

    @Override
    public Stream<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription multiSubscription,
            String pdpId) {
        if (!multiSubscription.hasSubscriptions()) {
            return singleton(MultiAuthorizationDecision.indeterminate());
        }
        val subscriptionId = idFactory.newRandom();
        val elements       = notifyOnSubscribePerElement(multiSubscription, pdpId);
        val raw            = rewireOnConfigChange(pdpId,
                maybePdp -> evaluateMulti(maybePdp, elements, subscriptionId, pdpId));
        val elementIds     = elements.stream().map(MultiSubscriptionElement::internalId).toList();
        return Streams.distinctUntilChanged(withUnsubscribeNotification(raw, elementIds),
                failure -> decisionStreamFailed(subscriptionId, failure,
                        indeterminateFor(elements, streamFailureVote(pdpId))));
    }

    private record MultiSubscriptionElement(IdentifiableAuthorizationSubscription item, String internalId) {}

    private List<MultiSubscriptionElement> notifyOnSubscribePerElement(MultiAuthorizationSubscription multiSubscription,
            String pdpId) {
        val listeners = lifecycleListeners();
        val elements  = new ArrayList<MultiSubscriptionElement>(multiSubscription.size());
        for (val item : multiSubscription) {
            val internalId = idFactory.newRandom();
            elements.add(new MultiSubscriptionElement(item, internalId));
            notifyOnSubscribe(listeners, internalId, item.subscription(), pdpId);
        }
        return elements;
    }

    private Stream<MultiAuthorizationDecision> evaluateMulti(Optional<CompiledPdp> maybePdp,
            List<MultiSubscriptionElement> elements, String subscriptionId, String pdpId) {
        if (maybePdp.isEmpty()) {
            return singleton(indeterminateFor(elements, noConfigurationVote(pdpId)));
        }
        val pdp = maybePdp.get();
        try {
            return multiVoteStream(elements, pdp, subscriptionId);
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return singleton(indeterminateFor(elements, errorVote(pdp, ERROR_EVALUATOR_THREW)));
        }
    }

    /**
     * Streams the {@link TracedVote}s the PDP produces for the subscription. Each
     * vote carries the verb, emit
     * timestamp, attribute dependency map, and the attribute bindings read. Re-evaluates on every
     * PDP configuration change with the
     * same semantics as {@link #decide}. The stream stays alive until the consumer
     * closes it.
     * <p>
     * Engine-internal: consumed by tooling (playground, tests) that needs the full
     * per-round trace, not just the final
     * decision.
     *
     * @param sub the authorization subscription
     * @param pdpId the id of the PDP configuration
     * @return the stream of traced votes
     */
    public Stream<TracedVote> gatherVotes(AuthorizationSubscription sub, String pdpId) {
        val subscriptionId = idFactory.newRandom();
        return rewireOnConfigChange(pdpId, maybePdp -> evaluateTracedVotes(maybePdp, sub, subscriptionId, pdpId));
    }

    private Stream<TracedVote> evaluateTracedVotes(Optional<CompiledPdp> maybePdp, AuthorizationSubscription sub,
            String subscriptionId, String pdpId) {
        try {
            return maybePdp.map(pdp -> tracedVoteStream(pdp, sub, subscriptionId))
                    .orElseGet(() -> singleton(tracedNoConfiguration(pdpId, timestampSource)));
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return singleton(tracedNoConfiguration(pdpId, timestampSource));
        }
    }

    /**
     * Engine-internal one-shot evaluation that records the coverage alongside
     * the vote. Not part of the public
     * {@link StreamingPolicyDecisionPoint} contract. Consumed by sapl-test and
     * tooling.
     *
     * @param sub the authorization subscription
     * @param pdpId the id of the PDP configuration
     * @return the vote with the coverage of its evaluation
     */
    public VoteWithCoverage decideOnceWithCoverage(AuthorizationSubscription sub, String pdpId) {
        val subscriptionId = idFactory.newRandom();
        try {
            return firstResult(pdpId, pdp -> coverageWithoutAttributeDependencies(pdp, sub, subscriptionId),
                    maybePdp -> evaluateCoverage(maybePdp, sub, subscriptionId, pdpId),
                    () -> new VoteWithCoverage(noConfigurationVote(pdpId), null),
                    pdp -> new VoteWithCoverage(errorVote(pdp, ERROR_INTERRUPTED), null));
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return new VoteWithCoverage(noConfigurationVote(pdpId), null);
        }
    }

    private @Nullable VoteWithCoverage coverageWithoutAttributeDependencies(CompiledPdp pdp,
            AuthorizationSubscription sub, String subscriptionId) {
        val initial = EvaluationLoop
                .guardingTheStack(() -> pdp.coverageVoter().evaluate(evaluationContext(pdp, sub, subscriptionId)));
        val vote    = initial.voteResult().vote();
        if (vote != null) {
            return new VoteWithCoverage(vote, initial.coverage());
        }
        return initial.voteResult().attributeDependencies().isEmpty()
                ? new VoteWithCoverage(errorVote(pdp, ERROR_VOTER_PRODUCED_NO_DECISION), initial.coverage())
                : null;
    }

    /**
     * Engine-internal streaming evaluation that emits a fresh
     * {@link VoteWithCoverage} every round. Coverage emissions
     * are NOT deduplicated and are buffered through a {@link QueueStream}: a slow
     * consumer must observe every round's
     * branch hits. Re-evaluates on every PDP configuration change, just like the
     * public decision methods.
     *
     * @param sub the authorization subscription
     * @param pdpId the id of the PDP configuration
     * @return the stream of votes with the coverage of each round
     */
    public Stream<VoteWithCoverage> decideWithCoverage(AuthorizationSubscription sub, String pdpId) {
        val subscriptionId = idFactory.newRandom();
        return rewireOnConfigChangeBuffered(pdpId, maybePdp -> evaluateCoverage(maybePdp, sub, subscriptionId, pdpId));
    }

    private Stream<VoteWithCoverage> evaluateCoverage(Optional<CompiledPdp> maybePdp, AuthorizationSubscription sub,
            String subscriptionId, String pdpId) {
        try {
            return maybePdp.map(pdp -> coverageStream(pdp, sub, subscriptionId))
                    .orElseGet(() -> singleton(new VoteWithCoverage(noConfigurationVote(pdpId), null)));
        } catch (RuntimeException e) {
            log.warn(ERROR_UNEXPECTED_EVALUATION, e);
            return singleton(new VoteWithCoverage(noConfigurationVote(pdpId), null));
        }
    }

    private Stream<VoteWithCoverage> coverageStream(CompiledPdp pdp, AuthorizationSubscription sub,
            String subscriptionId) {
        val out = new QueueStream<VoteWithCoverage>();
        startEvaluationLoop(pdp, sub, subscriptionId, pdp.coverageVoter()::evaluate, VoteResultWithCoverage::voteResult,
                (result, read) -> new VoteWithCoverage(result.voteResult().vote(), result.coverage()),
                vote -> new VoteWithCoverage(vote, null), out::put, out::complete, out::onClose);
        return out;
    }

    @Override
    public AuthorizationDecision decideOnce(AuthorizationSubscription sub) {
        return decideOnce(sub, DEFAULT_PDP_ID);
    }

    @Override
    public Stream<AuthorizationDecision> decide(AuthorizationSubscription sub) {
        return decide(sub, DEFAULT_PDP_ID);
    }

    @Override
    public Stream<IdentifiableAuthorizationDecision> decide(MultiAuthorizationSubscription multiSubscription) {
        return decide(multiSubscription, DEFAULT_PDP_ID);
    }

    @Override
    public Stream<MultiAuthorizationDecision> decideAll(MultiAuthorizationSubscription multiSubscription) {
        return decideAll(multiSubscription, DEFAULT_PDP_ID);
    }

    /**
     * Same as {@link #decideOnceWithCoverage(AuthorizationSubscription, String)}
     * for the default PDP id.
     *
     * @param sub the authorization subscription
     * @return the vote with the coverage of its evaluation
     */
    public VoteWithCoverage decideOnceWithCoverage(AuthorizationSubscription sub) {
        return decideOnceWithCoverage(sub, DEFAULT_PDP_ID);
    }

    /**
     * Same as {@link #decideWithCoverage(AuthorizationSubscription, String)} for
     * the default PDP id.
     *
     * @param sub the authorization subscription
     * @return the stream of votes with the coverage of each round
     */
    public Stream<VoteWithCoverage> decideWithCoverage(AuthorizationSubscription sub) {
        return decideWithCoverage(sub, DEFAULT_PDP_ID);
    }

    /**
     * Same as {@link #gatherVotes(AuthorizationSubscription, String)} for the
     * default PDP id.
     *
     * @param sub the authorization subscription
     * @return the stream of traced votes
     */
    public Stream<TracedVote> gatherVotes(AuthorizationSubscription sub) {
        return gatherVotes(sub, DEFAULT_PDP_ID);
    }

    /**
     * Spawns the configuration-change pump that drives {@code outputSink} with a
     * fresh inner evaluator on every
     * configuration change for {@code pdpId}. Configuration removals route to
     * {@code
     * Optional.empty()} so {@code innerFactory} can produce a "no configuration"
     * stream. Inner streams that complete
     * (e.g., static voters) leave the output silent until the next config event.
     * <p>
     * The output stream type is the caller's choice (latest-slot for dedup-friendly
     * decision flows, queued for coverage
     * where every emission must reach the consumer). The caller passes the put and
     * onClose method references and binds
     * them to whichever stream it returns to its consumer.
     */
    private <T> void switchOnConfig(String pdpId, Consumer<T> outputSink, Consumer<Runnable> closeBinder,
            Function<Optional<CompiledPdp>, Stream<? extends T>> innerFactory) {
        val configEvents   = configurationEventStream(pdpId);
        val innerStreamRef = new AtomicReference<Stream<? extends T>>();
        val innerPumpRef   = new AtomicReference<Thread>();
        val configPump     = EngineThreads.startVirtual(
                () -> driveConfigChanges(configEvents, innerStreamRef, innerPumpRef, outputSink, innerFactory));
        closeBinder.accept(() -> {
            configPump.interrupt();
            configEvents.close();
        });
    }

    private <T> void driveConfigChanges(Stream<Optional<CompiledPdp>> configEvents,
            AtomicReference<Stream<? extends T>> innerStreamRef, AtomicReference<Thread> innerPumpRef,
            Consumer<T> outputSink, Function<Optional<CompiledPdp>, Stream<? extends T>> innerFactory) {
        // Each config swap bumps the generation. A pump may only latch a value while
        // its
        // generation is current, so a stale decision from a superseded configuration
        // can
        // never overwrite the fresh one (the check and latch are atomic under
        // sinkLock).
        val sinkLock   = new ReentrantLock();
        val generation = new AtomicLong();
        try {
            while (!Thread.interrupted()) {
                val configState = configEvents.awaitNext();
                if (configState == null) {
                    return;
                }
                terminateCurrentInner(innerPumpRef, innerStreamRef);
                val newInner = innerFactory.apply(configState);
                val myGen    = generation.incrementAndGet();
                innerStreamRef.set(newInner);
                innerPumpRef.set(EngineThreads.startVirtual(() -> pumpInto(newInner,
                        value -> latchIfCurrent(sinkLock, generation, myGen, outputSink, value))));
            }
        } catch (InterruptedException expected) {
            Thread.currentThread().interrupt();
        } finally {
            terminateCurrentInner(innerPumpRef, innerStreamRef);
        }
    }

    private static <T> void latchIfCurrent(ReentrantLock sinkLock, AtomicLong generation, long myGen, Consumer<T> sink,
            T value) {
        sinkLock.lock();
        try {
            if (generation.get() == myGen) {
                sink.accept(value);
            }
        } finally {
            sinkLock.unlock();
        }
    }

    private static <T> void pumpInto(Stream<? extends T> source, Consumer<T> sink) {
        // try-with-resources closes the inner source on every exit, including its own
        // completion. terminateCurrentInner is only a backstop on config swap/teardown.
        try (source) {
            while (!Thread.interrupted()) {
                val value = source.awaitNext();
                if (value == null) {
                    return;
                }
                sink.accept(value);
            }
        } catch (InterruptedException expected) {
            Thread.currentThread().interrupt();
        }
    }

    private static <T> void terminateCurrentInner(AtomicReference<Thread> pumpRef,
            AtomicReference<Stream<? extends T>> streamRef) {
        val previousPump = pumpRef.getAndSet(null);
        if (previousPump != null) {
            previousPump.interrupt();
        }
        val previousInner = streamRef.getAndSet(null);
        if (previousInner != null) {
            previousInner.close();
        }
    }

    /**
     * Hot stream of compiled-PDP states for {@code pdpId}: emits the current
     * snapshot immediately, then one item on
     * every Load or Remove event. Stays alive until the consumer closes it.
     */
    private Stream<Optional<CompiledPdp>> configurationEventStream(String pdpId) {
        val                      out      = new LatestSlotStream<Optional<CompiledPdp>>();
        Consumer<PdpUpdateEvent> listener = event -> {
                                              switch (event) {
                                              case PdpUpdateEvent.Voter(var ignoredId, var voter) ->
                                                  out.put(Optional.of(voter));
                                              case PdpUpdateEvent.Removed(var ignoredId)          ->
                                                  out.put(Optional.empty());
                                              }
                                          };
        // subscribeToUpdates delivers the current configuration to the listener
        // under the source lock, so the initial value and any concurrent update
        // arrive in order and a stale configuration cannot latch here.
        pdpConfigurationSource.subscribeToUpdates(pdpId, listener);
        out.onClose(() -> pdpConfigurationSource.unsubscribeFromUpdates(pdpId, listener));
        return out;
    }

    private Stream<Vote> voteStream(CompiledPdp pdp, AuthorizationSubscription sub, String subscriptionId) {
        val out = new LatestSlotStream<Vote>();
        startEvaluationLoop(pdp, sub, subscriptionId, ctx -> evaluateVoter(pdp.voter(), ctx), Function.identity(),
                (result, read) -> result.vote(), Function.identity(), out::put, out::complete, out::onClose);
        return out;
    }

    private Stream<TracedVote> tracedVoteStream(CompiledPdp pdp, AuthorizationSubscription sub, String subscriptionId) {
        val out = new LatestSlotStream<TracedVote>();
        startEvaluationLoop(pdp, sub, subscriptionId, ctx -> evaluateVoter(pdp.voter(), ctx), Function.identity(),
                (result, read) -> new TracedVote(result.vote(), timestampSource.instant(),
                        result.attributeDependencies().reads(), read),
                vote -> TracedVote.of(vote, timestampSource.instant()), out::put, out::complete, out::onClose);
        return out;
    }

    /**
     * Starts the evaluation loop of one authorization subscription and
     * connects it to an output stream. This is the one place where the PDP
     * evaluates over time, for plain votes, traced votes and votes with
     * coverage alike.
     * <p>
     * Every evaluation runs through the head value capture loop with the
     * captured head values of this authorization subscription.
     *
     * @param <R> the result of an evaluation
     * @param <T> what the output stream carries
     * @param evaluate evaluates the PDP against an evaluation context
     * @param voteResultOf the vote and the dependencies of a result
     * @param output the output for a result that is a decision, given the
     * attribute bindings the evaluation read
     * @param outputOfError the output for an error vote
     * @param put puts an output into the stream
     * @param complete completes the stream when no attribute dependency is
     * left. The stream towards the PEP stays open, because a new PDP
     * configuration can still change the decision
     * @param onClose registers what closing the stream has to end
     */
    private <R, T> void startEvaluationLoop(CompiledPdp pdp, AuthorizationSubscription sub, String subscriptionId,
            Function<EvaluationContext, R> evaluate, Function<R, VoteResult> voteResultOf,
            BiFunction<R, Map<AttributeFinderInvocation, AttributeBinding>, T> output, Function<Vote, T> outputOfError,
            Consumer<T> put, Runnable complete, Consumer<Runnable> onClose) {
        val                                baseCtx                 = evaluationContext(pdp, sub, subscriptionId);
        val                                capturedHeadValues      = new CapturedHeadValues();
        Function<R, AttributeDependencies> attributeDependenciesOf = result -> voteResultOf.apply(result)
                .attributeDependencies();
        val                                loop                    = EvaluationLoop.start(attributeBroker,
                subscriptionId,
                attributeBindings -> EvaluationLoop.captureHeadValues(capturedHeadValues, attributeBindings,
                        () -> evaluate.apply(baseCtx.withAttributeBindings(attributeBindings)
                                .withCapturedHeadValues(capturedHeadValues)),
                        attributeDependenciesOf),
                attributeDependenciesOf, (result, attributeBindings) -> {
                                                                               val voteResult = voteResultOf
                                                                                       .apply(result);
                                                                               if (voteResult.vote() != null) {
                                                                                   put.accept(output.apply(result,
                                                                                           Voters.readAttributeBindings(
                                                                                                   voteResult,
                                                                                                   attributeBindings,
                                                                                                   capturedHeadValues)));
                                                                               } else if (voteResult
                                                                                       .attributeDependencies()
                                                                                       .isEmpty()) {
                                                                                   put.accept(outputOfError
                                                                                           .apply(errorVote(pdp,
                                                                                                   ERROR_VOTER_PRODUCED_NO_DECISION)));
                                                                               }
                                                                           },
                failure -> put.accept(outputOfError.apply(errorVote(pdp, ERROR_EVALUATOR_THREW))), complete);
        onClose.accept(loop::close);
    }

    /**
     * Builds a {@link TracedVote} from a freshly-computed {@link VoteResult} plus
     * the attribute bindings the evaluation read.
     *
     * @param result the result of the evaluation
     * @param attributeBindings the attribute bindings the evaluation had
     * @param capturedHeadValues the head values the evaluation captured
     * @param timestampSource the source of the timestamp of the vote
     * @return the traced vote
     */
    public static TracedVote buildTracedVote(VoteResult result,
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings, CapturedHeadValues capturedHeadValues,
            InstantSource timestampSource) {
        return new TracedVote(result.vote(), timestampSource.instant(), result.attributeDependencies().reads(),
                Voters.readAttributeBindings(result, attributeBindings, capturedHeadValues));
    }

    private Stream<MultiAuthorizationDecision> multiVoteStream(List<MultiSubscriptionElement> elements, CompiledPdp pdp,
            String subscriptionId) {
        val out = new LatestSlotStream<MultiAuthorizationDecision>();
        // Every contained authorization subscription has captured head values of its own. The ids
        // of the head attribute finders are the same for all of them, because they evaluate the
        // same compiled policies.
        val capturedHeadValues = new HashMap<String, CapturedHeadValues>();
        val loop               = EvaluationLoop.start(attributeBroker, subscriptionId,
                attributeBindings -> evaluateElements(elements, pdp, attributeBindings, capturedHeadValues,
                        timestampSource, hasDecisionInterceptors() ? this::observePerSubTrace : null),
                MultiEvaluation::attributeDependencies, (evaluation, attributeBindings) -> {
                                           if (evaluation.decision() != null) {
                                               out.put(evaluation.decision());
                                           }
                                       },
                failure -> out.put(indeterminateFor(elements, errorVote(pdp, ERROR_EVALUATOR_THREW))), out::complete);
        out.onClose(loop::close);
        return out;
    }

    /**
     * The result of evaluating every contained authorization subscription of a
     * multi-subscription against the same attribute bindings.
     *
     * @param decision the decisions, or null if a contained authorization
     * subscription has no decision yet
     * @param attributeDependencies the dependencies of all contained
     * authorization subscriptions together
     */
    public record MultiEvaluation(
            @Nullable MultiAuthorizationDecision decision,
            AttributeDependencies attributeDependencies) {}

    /**
     * Evaluates every contained authorization subscription of a
     * multi-subscription against the same attribute bindings. Each one runs
     * through the head value capture loop with captured head values of its
     * own. If one of them has no decision yet, there is no decision for the
     * multi-subscription. Its dependencies still count, also those of the
     * contained authorization subscriptions after it.
     *
     * @param items the contained authorization subscriptions
     * @param pdp the compiled PDP configuration
     * @param subscriptionId the id of the multi-subscription
     * @param attributeBindings the attribute bindings all of them are evaluated
     * against
     * @param capturedHeadValues the captured head values of each contained
     * authorization subscription, by its id
     * @param timestampSource the source of the timestamps of the traced votes
     * @param perSubTraceObserver gets the traced vote of each contained
     * authorization subscription and returns the decision to hand out, or
     * {@code null} to hand out the decision of the vote as it is
     * @return the decisions and the dependencies of all contained authorization
     * subscriptions
     */
    public static MultiEvaluation evaluateAll(List<IdentifiableAuthorizationSubscription> items, CompiledPdp pdp,
            String subscriptionId, Map<AttributeFinderInvocation, AttributeBinding> attributeBindings,
            Map<String, CapturedHeadValues> capturedHeadValues, InstantSource timestampSource,
            @Nullable BiFunction<TracedVote, IdentifiableAuthorizationSubscription, AuthorizationDecision> perSubTraceObserver) {
        val elements = items.stream().map(item -> new MultiSubscriptionElement(item, subscriptionId)).toList();
        return evaluateElements(elements, pdp, attributeBindings, capturedHeadValues, timestampSource,
                perSubTraceObserver == null ? null
                        : (trace, element) -> perSubTraceObserver.apply(trace, element.item()));
    }

    private static MultiEvaluation evaluateElements(List<MultiSubscriptionElement> elements, CompiledPdp pdp,
            Map<AttributeFinderInvocation, AttributeBinding> attributeBindings,
            Map<String, CapturedHeadValues> capturedHeadValues, InstantSource timestampSource,
            @Nullable BiFunction<TracedVote, MultiSubscriptionElement, AuthorizationDecision> perSubTraceObserver) {
        val multi                 = new MultiAuthorizationDecision();
        val attributeDependencies = new AttributeDependencies();
        var undecided             = false;
        for (val element : elements) {
            val item     = element.item();
            val captured = capturedHeadValues.computeIfAbsent(item.subscriptionId(),
                    ignored -> new CapturedHeadValues());
            val ctx      = evaluationContext(pdp, item.subscription(), element.internalId())
                    .withAttributeBindings(attributeBindings).withCapturedHeadValues(captured);
            val result   = EvaluationLoop.captureHeadValues(captured, attributeBindings,
                    () -> evaluateVoter(pdp.voter(), ctx), VoteResult::attributeDependencies);
            attributeDependencies.merge(result.attributeDependencies());
            val vote = result.vote();
            if (undecided || vote == null) {
                undecided = true;
                continue;
            }
            val decision = perSubTraceObserver == null ? vote.authorizationDecision()
                    : perSubTraceObserver.apply(buildTracedVote(result, attributeBindings, captured, timestampSource),
                            element);
            multi.setDecision(item.subscriptionId(), decision);
        }
        return new MultiEvaluation(undecided ? null : multi, attributeDependencies);
    }

    /**
     * Dispatches a {@link Voter} variant to its evaluator. A vote that is fixed
     * or needs no attributes has no attribute dependencies.
     *
     * @param voter the voter
     * @param ctx the evaluation context
     * @return the vote with its attribute dependencies
     */
    public static VoteResult evaluateVoter(Voter voter, EvaluationContext ctx) {
        return switch (voter) {
        case Vote v        -> new VoteResult(v, new AttributeDependencies());
        case PureVoter p   -> new VoteResult(p.vote(ctx), new AttributeDependencies());
        case StreamVoter s -> s.evaluate(ctx);
        };
    }

    private Stream<IdentifiableAuthorizationDecision> identifiableChangeStream(
            Stream<MultiAuthorizationDecision> source, AtomicReference<MultiAuthorizationDecision> previousRef) {
        val out  = new LatestIdentifiableDecisionStream();
        val pump = EngineThreads.startVirtual(() -> pumpChangedDecisions(source, previousRef, out));
        out.onClose(() -> {
            pump.interrupt();
            source.close();
        });
        return out;
    }

    private static void pumpChangedDecisions(Stream<MultiAuthorizationDecision> source,
            AtomicReference<MultiAuthorizationDecision> previousRef, LatestIdentifiableDecisionStream out) {
        try {
            while (true) {
                val current = source.awaitNext();
                if (current == null) {
                    return;
                }
                emitDecisionDiffs(current, previousRef.getAndSet(current), out);
            }
        } catch (InterruptedException expected) {
            Thread.currentThread().interrupt();
        } finally {
            out.complete();
            source.close();
        }
    }

    private static void emitDecisionDiffs(MultiAuthorizationDecision current, MultiAuthorizationDecision previous,
            LatestIdentifiableDecisionStream out) {
        for (val identifiable : current) {
            out.put(identifiable);
        }
        if (previous == null) {
            return;
        }
        for (val identifiable : previous) {
            if (current.getDecision(identifiable.subscriptionId()) == null) {
                out.put(new IdentifiableAuthorizationDecision(identifiable.subscriptionId(),
                        AuthorizationDecision.INDETERMINATE));
            }
        }
    }

    private static Vote streamFailureVote(String pdpId) {
        val metadata = new PdpVoterMetadata("decision-stream", pdpId, "none", null, Outcome.PERMIT_OR_DENY, false);
        return Vote.error(new ErrorValue(ERROR_DECISION_STREAM_FAILED), metadata);
    }

    private MultiAuthorizationDecision indeterminateFor(List<MultiSubscriptionElement> elements, Vote error) {
        val multiDecision = new MultiAuthorizationDecision();
        val trace         = hasDecisionInterceptors() ? TracedVote.of(error, timestampSource.instant()) : null;
        for (val element : elements) {
            if (trace != null) {
                observePerSubTrace(trace, element);
            }
            multiDecision.setDecision(element.item().subscriptionId(), AuthorizationDecision.INDETERMINATE);
        }
        return multiDecision;
    }

    private static <T> Stream<T> singleton(T value) {
        val out = new LatestSlotStream<T>();
        out.put(value);
        out.complete();
        return out;
    }

    private static <S, T> Stream<T> mapStream(Stream<S> source, Function<S, T> mapper) {
        val out  = new LatestSlotStream<T>();
        val pump = EngineThreads.startVirtual(() -> {
                     try {
                         while (true) {
                             val v = source.awaitNext();
                             if (v == null) {
                                 return;
                             }
                             out.put(mapper.apply(v));
                         }
                     } catch (InterruptedException expected) {
                         Thread.currentThread().interrupt();
                     } finally {
                         out.complete();
                         source.close();
                     }
                 });
        out.onClose(() -> {
            pump.interrupt();
            source.close();
        });
        return out;
    }

    private <T> Stream<T> withUnsubscribeNotification(Stream<T> source, String subscriptionId) {
        return withUnsubscribeNotification(source, List.of(subscriptionId));
    }

    private <T> Stream<T> withUnsubscribeNotification(Stream<T> source, List<String> subscriptionIds) {
        val out  = new LatestSlotStream<T>();
        val pump = EngineThreads.startVirtual(() -> {
                     try {
                         while (true) {
                             val v = source.awaitNext();
                             if (v == null) {
                                 return;
                             }
                             out.put(v);
                         }
                     } catch (InterruptedException expected) {
                         Thread.currentThread().interrupt();
                     } finally {
                         out.complete();
                         source.close();
                         val listeners = lifecycleListeners();
                         for (val subscriptionId : subscriptionIds) {
                             notifyOnUnsubscribe(listeners, subscriptionId);
                         }
                     }
                 });
        out.onClose(() -> {
            pump.interrupt();
            source.close();
        });
        return out;
    }

    /**
     * Builds the per-evaluation {@link EvaluationContext}. Shared with the reactive
     * PDP so context wiring (pdpId, configurationId, subscriptionId) is one
     * assembly.
     *
     * @param pdp the compiled PDP configuration
     * @param sub the authorization subscription
     * @param subscriptionId the id of the subscription
     * @return the evaluation context
     */
    public static EvaluationContext evaluationContext(CompiledPdp pdp, AuthorizationSubscription sub,
            String subscriptionId) {
        return EvaluationContext.of(pdp.metadata().pdpId(), pdp.metadata().configurationId(), subscriptionId, sub);
    }

    private AuthorizationDecision observePerSubTrace(TracedVote perSubTraced, MultiSubscriptionElement element) {
        return dispatchDecisionObservers(decisionInterceptors(), perSubTraced, perSubTraced.timestamp(),
                element.internalId(), element.item().subscription());
    }

    /**
     * Synthesises the "no PDP configuration" vote returned to consumers subscribing
     * while the bound pdpId has no
     * compiled configuration.
     *
     * @param pdpId the id of the PDP configuration
     * @return the INDETERMINATE vote that names the missing configuration
     */
    public static Vote noConfigurationVote(String pdpId) {
        val metadata = new PdpVoterMetadata("no-configuration", pdpId, "none", null, Outcome.PERMIT_OR_DENY, false);
        return Vote.error(new ErrorValue(ERROR_NO_PDP_CONFIGURATION.formatted(pdpId)), metadata);
    }

    /**
     * Wraps {@link #noConfigurationVote(String)} as a {@link TracedVote} with the
     * current emit timestamp.
     *
     * @param pdpId the id of the PDP configuration
     * @param timestampSource the source of the timestamp of the vote
     * @return the traced vote
     */
    public static TracedVote tracedNoConfiguration(String pdpId, InstantSource timestampSource) {
        return TracedVote.of(noConfigurationVote(pdpId), timestampSource.instant());
    }

    /**
     * Builds an INDETERMINATE vote attributed to the supplied {@code pdp}'s
     * metadata, carrying {@code message} as the
     * error.
     *
     * @param pdp the compiled PDP configuration
     * @param message the message of the error
     * @return the INDETERMINATE vote
     */
    public static Vote errorVote(CompiledPdp pdp, String message) {
        return Vote.error(new ErrorValue(message), pdp.metadata());
    }

    /**
     * Fires {@code onSubscribe} on every registered listener. A misbehaving
     * observer cannot affect authorization correctness, so exceptions are isolated
     * and logged once per listener class. A stack overflow is isolated and logged
     * as well, since the stack has unwound when it is caught. Every other
     * {@link VirtualMachineError} is never masked. Shared with the reactive PDP.
     *
     * @param listeners the listeners
     * @param subscriptionId the id of the subscription
     * @param sub the authorization subscription
     * @param pdpId the id of the PDP configuration
     */
    public static void notifyOnSubscribe(List<SubscriptionLifecycleListener> listeners, String subscriptionId,
            AuthorizationSubscription sub, String pdpId) {
        for (val listener : listeners) {
            try {
                listener.onSubscribe(subscriptionId, sub, pdpId);
            } catch (Throwable t) {
                isolateObserverFailure(t, listener, subscriptionId);
            }
        }
    }

    /**
     * Fires {@code onUnsubscribe} on every registered listener. Exceptions are
     * swallowed. See
     * {@link #notifyOnSubscribe(List, String, AuthorizationSubscription, String)}.
     *
     * @param listeners the listeners
     * @param subscriptionId the id of the subscription
     */
    public static void notifyOnUnsubscribe(List<SubscriptionLifecycleListener> listeners, String subscriptionId) {
        for (val listener : listeners) {
            try {
                listener.onUnsubscribe(subscriptionId);
            } catch (Throwable t) {
                isolateObserverFailure(t, listener, subscriptionId);
            }
        }
    }

    /**
     * Fires {@code onDecision} on every registered interceptor and returns the
     * decision to hand out. Exceptions are swallowed. See
     * {@link #notifyOnSubscribe(List, String, AuthorizationSubscription, String)}.
     * An interceptor that overflows the stack on a decision, most likely on a
     * value nested too deeply, makes the decision INDETERMINATE: a decision the
     * engine cannot walk is not handed out.
     *
     * @param interceptors the decision interceptors
     * @param decision the traced decision
     * @param timestamp the time of the decision
     * @param subscriptionId the id of the subscription
     * @param sub the authorization subscription
     * @return the decision, or INDETERMINATE if an interceptor overflowed the
     * stack on it
     */
    public static AuthorizationDecision dispatchDecisionObservers(List<DecisionInterceptor> interceptors,
            TracedDecision decision, Instant timestamp, String subscriptionId, AuthorizationSubscription sub) {
        var overflowed = false;
        for (val interceptor : interceptors) {
            try {
                interceptor.onDecision(decision, timestamp, subscriptionId, sub);
            } catch (StackOverflowError e) {
                observerOverflowLog.warn(WARN_INTERCEPTOR_OVERFLOWED, interceptor.getClass().getName(), subscriptionId);
                overflowed = true;
            } catch (Throwable t) {
                isolateObserverFailure(t, interceptor, subscriptionId);
            }
        }
        return overflowed ? AuthorizationDecision.INDETERMINATE : decision.authorizationDecision();
    }

    private static void isolateObserverFailure(Throwable t, Object observer, String subscriptionId) {
        if (t instanceof StackOverflowError) {
            observerOverflowLog.warn(WARN_LISTENER_OVERFLOWED, observer.getClass().getName(), subscriptionId);
            return;
        }
        if (t instanceof VirtualMachineError vme) {
            throw vme;
        }
        if (warnedListenerClasses.add(observer.getClass().getName())) {
            log.warn(WARN_LISTENER_THREW, observer.getClass().getName(), t);
        }
    }

    private static <T> T decisionStreamFailed(String subscriptionId, Exception failure, T indeterminate) {
        decisionStreamFailureLog.warn(WARN_DECISION_STREAM_FAILED, subscriptionId, failure.getMessage());
        return indeterminate;
    }
}
