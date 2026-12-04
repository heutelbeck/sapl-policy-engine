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
package io.sapl.attributes.broker.pip;

import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.api.model.Value;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.pip.AttributeSourceCall.Origin;
import io.sapl.attributes.broker.pip.BrokerState.Effects;
import io.sapl.attributes.broker.pip.BrokerState.GraceStart;
import io.sapl.attributes.broker.pip.BrokerState.KeySubscription;
import io.sapl.attributes.broker.pip.BrokerState.Notification;
import io.sapl.attributes.broker.pip.BrokerState.Opened;
import io.sapl.attributes.broker.pip.BrokerState.SourceStart;
import io.sapl.attributes.broker.repository.RepositoryKey;
import io.sapl.attributes.broker.repository.RepositoryUpdate;
import io.sapl.attributes.broker.repository.SubscribedBinding;
import io.sapl.documentation.LibraryDocumentationExtractor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * In-memory {@link AttributeBroker} backed by a catalog of Policy Information
 * Points that can change at runtime, with an optional {@link
 * AttributeRepository} for invocations that no PIP serves.
 * <p>
 * Two surfaces on one object. Subscribers use the {@link AttributeBroker}
 * interface to open and close subscriptions and to receive attribute bindings.
 * Whoever manages PIPs uses {@link #load}, {@link #swap} and {@link
 * PipHandle#unload} to change the catalog at runtime.
 * <p>
 * Changes of the catalog are atomic. A failed {@link #load} or {@link #swap}
 * leaves the catalog unchanged. No two attribute finders may have the same
 * fully-qualified name and parameter shape. This is enforced when a PIP is
 * loaded, so that every invocation resolves to at most one attribute finder.
 * <p>
 * The broker has two parts. Its state, {@link BrokerState}, knows every
 * attribute subscription with its source and every subscriber with its
 * attribute dependencies. It changes only in steps that run under the one lock
 * of the broker and that call no code of a PIP, of the attribute repository or
 * of a subscriber. Each step returns what has to happen outside. This class
 * carries that out after it has released the lock: it calls attribute finders
 * and follows their wrappers, subscribes keys at the attribute repository,
 * waits for grace periods and notifies subscribers. What comes back from
 * outside is a step again. So nobody ever waits for somebody else while holding
 * the lock, and {@link #open} returns without waiting for a source.
 * <p>
 * A PIP that serves an invocation is its exclusive source. Otherwise the
 * attribute repository is the source. Without an attribute repository the
 * attribute subscription has no source and is UNDEFINED. The PIP is
 * authoritative for its invocations. An UNDEFINED of a PIP stays UNDEFINED and
 * is never replaced by a value of the attribute repository. When a PIP takes
 * the place of another source, the last attribute binding stays until the new
 * PIP delivers a value. A subscriber of an unloaded PIP keeps its attribute
 * dependency. It is served by the attribute repository, or it is UNDEFINED when
 * no repository is configured.
 * <p>
 * The attribute finder of a PIP is called by its wrapper, on a thread of the
 * wrapper. So {@link #open}, {@link #load} and {@link #swap} never wait for an
 * attribute finder, and one that hangs holds up only its own attribute. The
 * time the call takes counts against the {@code initialTimeOut} of the
 * invocation. An attribute without a first value within that time is bound to
 * an error value. A PIP that is replaced delivers nothing any more from the
 * step that replaces it. Its last attribute binding stays until the new source
 * delivers.
 * <p>
 * The broker registers as the listener of the attribute repository and
 * subscribes the key of every attribute subscription the attribute repository
 * serves. The repository tells one {@link RepositoryUpdate} for every
 * transaction that changes one of these keys. The updates are numbered. The
 * broker applies them in the order of their numbers, and an update that arrives
 * early waits for the ones before it. All attribute bindings of one update are
 * in place within one step, and a notification captures its attribute bindings
 * within one step. So no notification can capture only half of a transaction
 * of the repository. Subscribing a key tells its binding and the number of the
 * last update. The binding holds once every update up to that number is
 * applied. So an attribute that a policy discovers late never stands beside a
 * value it was never bound together with.
 * <p>
 * The notifications of one subscriber never overlap. Whoever starts a
 * notification runs every further one until none is needed. The first
 * attribute bindings of newly added attribute dependencies are collected
 * together. An update of an attribute binding that was already delivered can
 * cause a notification while new attribute dependencies are still unbound. A
 * notification that becomes necessary on a thread that runs code of a PIP runs
 * on a thread of its own.
 * <p>
 * Code of a PIP may open subscriptions at this broker, for example when it
 * asks the PDP for a decision. The broker knows the attribute subscription such
 * a subscriber feeds. If one of its attribute dependencies would be fed by the
 * result of that subscriber again, directly or through further PIPs, the
 * attribute would depend on its own value. That attribute dependency is bound
 * to an error value at once. Asking for a fresh attribute subscription does
 * not get around this. The detection of such a dependency cycle has limits. It
 * works only for a call of {@link #open} on the thread that calls the
 * attribute finder or reads its stream. A PIP that hands its work to another
 * thread, or a dependency cycle that leaves the process, for example through a
 * service whose own policy enforcement asks this PDP, is not detected. Such a
 * dependency cycle does not block anything. Each attribute in it stays without
 * a value until its {@code initialTimeOut} binds it to an error value.
 * <p>
 * Attribute subscriptions are shared by invocation key, not by attribute name
 * alone. An invocation that asks for a fresh one and is served by a PIP gets a
 * new attribute subscription instead of an existing one. A later invocation
 * that does not ask for a fresh one can share it. At the attribute repository
 * fresh has no meaning, and every invocation with the same key shares one
 * attribute subscription there. An attribute subscription without subscribers
 * stays open for its grace period, so that a new subscriber can share it
 * without connecting the source again.
 *
 * @since 4.1.0
 */
@Slf4j
public final class PolicyInformationPointAttributeBroker implements AttributeBroker {

    static final String ERROR_ATTRIBUTE_ARGUMENT_NULL                 = "An argument of an attribute dependency must not be null.";
    static final String ERROR_ATTRIBUTE_DEPENDENCY_NULL               = "An attribute dependency must not be null.";
    static final String ERROR_CLOCK_FAILED                            = "The clock of the attribute broker failed (engine invariant: reading the time must never throw). Observations are recorded at the epoch: {}";
    static final String ERROR_HANDLE_NOT_LOADED                       = "Cannot swap PIP: handle for '%s' is not currently loaded.";
    static final String ERROR_LISTENER_THREW                          = "The listener of subscription {} threw, which it must never do. This update is ignored: {}";
    static final String ERROR_REPOSITORY_FAILED                       = "The attribute repository failed: %s";
    static final String ERROR_REPOSITORY_TOLD_NOTHING                 = "The attribute repository told nothing when a key was subscribed, which it must never do.";
    static final String ERROR_REPOSITORY_UNSUBSCRIBE                  = "Failed to unsubscribe the attribute '{}' at the attribute repository.";
    static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_INVALID = "The listener of subscription {} returned no attribute dependencies, which it must never do. This update is ignored and the attribute dependencies stay as they are.";
    static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCY_NULL      = "The listener of subscription {} returned an attribute dependency that is null, which it must never do. This update is ignored and the attribute dependencies stay as they are.";
    static final String ERROR_SOURCE_NOT_ATTACHED                     = "Could not attach the source of attribute '{}' (engine invariant: attaching a source must never throw). Its subscribers observe an error value: {}";

    private static final String DEBUG_DELIVERY_THREW = "Reading the wrapper of attribute '{}' threw: {}";

    // Fair, so that steps run in the order they were asked for.
    private final ReentrantLock lock    = new ReentrantLock(true);
    private final PipCatalog    catalog = new PipCatalog();
    private final BrokerState   state;

    private final ScheduledExecutorService      gracePeriodScheduler;
    private final @Nullable AttributeRepository attributeRepository;
    private final InstantSource                 timestampSource;

    private final LogThrottle connectionFailureLog  = new LogThrottle();
    private final LogThrottle clockFailureLog       = new LogThrottle();
    private final LogThrottle listenerFailureLog    = new LogThrottle();
    private final LogThrottle unsubscribeFailureLog = new LogThrottle();

    /** No attribute repository. */
    public PolicyInformationPointAttributeBroker() {
        this(null);
    }

    /**
     * Constructs a broker with an attribute repository. Invocations that have no
     * matching PIP are served by {@code attributeRepository} (typically an
     * {@link io.sapl.attributes.broker.repository.InMemoryAttributeRepository}).
     * The broker registers as the one listener of the repository.
     * <p>
     * How long an attribute subscription stays open after its last attribute
     * dependency is gone is an option of its invocation,
     * {@link io.sapl.api.attributes.AttributeOptions#gracePeriod()}.
     *
     * @param attributeRepository repository that serves invocations with no
     * matching PIP. {@code null} means subscribers see UNDEFINED for such
     * invocations.
     * @throws IllegalStateException if the repository has a listener already
     */
    public PolicyInformationPointAttributeBroker(@Nullable AttributeRepository attributeRepository) {
        this(attributeRepository, InstantSource.system());
    }

    /**
     * As {@link #PolicyInformationPointAttributeBroker(AttributeRepository)}, with
     * an explicit clock for the timestamps of attribute bindings. The clock is read
     * when a value arrives at the broker, so the timestamp is the time the value
     * arrived, not the time a subscriber captured it.
     *
     * @param attributeRepository repository that serves invocations with no
     * matching PIP. {@code null} means subscribers see UNDEFINED for such
     * invocations.
     * @param timestampSource clock for the timestamps of attribute bindings
     * @throws IllegalStateException if the repository has a listener already
     */
    public PolicyInformationPointAttributeBroker(@Nullable AttributeRepository attributeRepository,
            @NonNull InstantSource timestampSource) {
        this.attributeRepository = attributeRepository;
        this.timestampSource     = timestampSource;
        this.state               = new BrokerState(attributeRepository != null, catalog::resolve);
        val scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            val thread = Thread.ofVirtual().unstarted(runnable);
            thread.setName("PolicyInformationPointAttributeBroker-grace-period");
            return thread;
        });
        scheduler.setRemoveOnCancelPolicy(true);
        this.gracePeriodScheduler = scheduler;
        if (attributeRepository != null) {
            attributeRepository.registerListener(this::applyRepositoryUpdate);
        }
    }

    /**
     * Loads the given PIP instance and registers all of its annotated attribute
     * methods. Atomic: either every attribute finder the instance offers is
     * registered and a handle is returned, or the call throws
     * {@link PipLoadException} and the catalog is unchanged.
     *
     * @param pipInstance a fully-constructed PIP instance whose class is annotated
     * with {@link PolicyInformationPoint}
     * @return a handle the caller may use to unload or swap this PIP
     * @throws PipLoadException if the class is not annotated, if its declared name
     * is not a single identifier, if any annotated method has an invalid
     * signature, or if any of its attribute finders collides with a registered one
     */
    public PipHandle load(@NonNull Object pipInstance) {
        val namespace = PipCatalog.readNamespace(pipInstance);
        log.debug("Loading PIP '{}' from class {}", namespace, pipInstance.getClass().getName());
        val specs  = PipCatalog.extractSpecs(pipInstance, namespace);
        val handle = new PipHandleImpl(namespace,
                LibraryDocumentationExtractor.extractPolicyInformationPoint(pipInstance.getClass()));
        val now    = now();
        step(() -> {
            catalog.check(namespace, specs, null);
            catalog.add(handle, specs);
            return state.catalogChanged(now);
        });
        log.debug("Loaded PIP '{}' with {} attribute(s)", namespace, specs.size());
        return handle;
    }

    /**
     * Replaces a loaded PIP by another one in one step. Every attribute
     * subscription the old one served moves to what serves it now.
     *
     * @param oldHandle the handle to replace (must currently be loaded)
     * @param newInstance the new PIP instance
     * @return a new handle for {@code newInstance}. {@code oldHandle} is marked
     * unloaded.
     * @throws PipLoadException on the same conditions as {@link #load}, plus when
     * {@code oldHandle} is not currently loaded
     */
    public PipHandle swap(@NonNull PipHandle oldHandle, @NonNull Object newInstance) {
        if (!(oldHandle instanceof PipHandleImpl existingHandle) || existingHandle.broker() != this) {
            throw new PipLoadException(ERROR_HANDLE_NOT_LOADED.formatted(oldHandle.pipName()));
        }
        val namespace = PipCatalog.readNamespace(newInstance);
        log.debug("Swapping PIP '{}' -> '{}' (new class {})", existingHandle.pipName(), namespace,
                newInstance.getClass().getName());
        val specs     = PipCatalog.extractSpecs(newInstance, namespace);
        val newHandle = new PipHandleImpl(namespace,
                LibraryDocumentationExtractor.extractPolicyInformationPoint(newInstance.getClass()));
        val now       = now();
        step(() -> {
            if (!catalog.contains(existingHandle)) {
                throw new PipLoadException(ERROR_HANDLE_NOT_LOADED.formatted(existingHandle.pipName()));
            }
            catalog.check(namespace, specs, existingHandle);
            catalog.remove(existingHandle);
            existingHandle.loaded.set(false);
            catalog.add(newHandle, specs);
            return state.catalogChanged(now);
        });
        log.debug("Swapped PIP '{}' for '{}'", existingHandle.pipName(), namespace);
        return newHandle;
    }

    /**
     * Lists the currently loaded PIP handles.
     *
     * @return the handles of the PIPs that are loaded at the moment of the call
     */
    public Set<PipHandle> catalog() {
        lock.lock();
        try {
            return catalog.handles();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns documentation for the currently loaded PIPs.
     *
     * @return the {@link LibraryDocumentation} for every PIP currently in the
     * catalog, in load order
     */
    public List<LibraryDocumentation> documentation() {
        lock.lock();
        try {
            return catalog.documentation();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Resolves an invocation to the attribute finder that serves it.
     *
     * @param invocation the invocation
     * @return the attribute finder, or {@link Optional#empty()} if no loaded PIP
     * serves this invocation
     */
    public Optional<AttributeFinderSpecification> resolve(@NonNull AttributeFinderInvocation invocation) {
        lock.lock();
        try {
            return Optional.ofNullable(catalog.resolve(invocation));
        } finally {
            lock.unlock();
        }
    }

    @Override
    public AttributeDependenciesSubscription open(@NonNull String authorizationSubscriptionId,
            @NonNull Set<AttributeFinderInvocation> initialAttributeDependencies,
            @NonNull AttributeBindingsListener listener) {
        if (authorizationSubscriptionId.isBlank()) {
            throw new IllegalArgumentException(ERROR_AUTHORIZATION_SUBSCRIPTION_ID_BLANK);
        }
        val initialDependencies = new LinkedHashSet<>(initialAttributeDependencies);
        if (initialDependencies.isEmpty()) {
            throw new IllegalArgumentException(ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY);
        }
        if (initialDependencies.contains(null)) {
            throw new IllegalArgumentException(ERROR_ATTRIBUTE_DEPENDENCY_NULL);
        }
        if (initialDependencies.stream()
                .anyMatch(dependency -> dependency.arguments().stream().anyMatch(Objects::isNull))) {
            throw new IllegalArgumentException(ERROR_ATTRIBUTE_ARGUMENT_NULL);
        }
        val    origin = originOnThisThread();
        val    now    = now();
        Opened opened;
        lock.lock();
        try {
            opened = state.open(authorizationSubscriptionId, initialDependencies, listener, origin, now);
        } finally {
            lock.unlock();
        }
        carryOut(opened.effects());
        return new Subscriber(opened.subscriberId(), authorizationSubscriptionId);
    }

    @Override
    public void close() {
        step(state::close);
        gracePeriodScheduler.shutdownNow();
    }

    /** How many attribute subscriptions there are right now, those in their grace period included. */
    int attributeSubscriptionCount() {
        lock.lock();
        try {
            return state.attributeSubscriptionCount();
        } finally {
            lock.unlock();
        }
    }

    /** The attribute subscription the PIP code on this thread feeds, if this broker called it. */
    private @Nullable Long originOnThisThread() {
        val origin = AttributeSourceCall.origin();
        return origin != null && origin.broker() == this ? origin.attributeSubscriptionId() : null;
    }

    private Instant now() {
        try {
            return timestampSource.instant();
        } catch (RuntimeException e) {
            if (clockFailureLog.isDue()) {
                log.error(ERROR_CLOCK_FAILED, e.getMessage(), e);
            }
            return Instant.EPOCH;
        }
    }

    /** Runs one step of the state under the lock and carries out what it leads to. */
    private void step(Supplier<Effects> step) {
        Effects effects;
        lock.lock();
        try {
            effects = step.get();
        } finally {
            lock.unlock();
        }
        carryOut(effects);
    }

    private void carryOut(Effects effects) {
        effects.released.forEach(PolicyInformationPointAttributeBroker::release);
        effects.unsubscribe.forEach(this::unsubscribe);
        subscribe(effects.subscribe);
        effects.start.forEach(this::follow);
        effects.grace.forEach(this::awaitGracePeriod);
        effects.notify.forEach(this::requestNotification);
    }

    private static void release(AutoCloseable released) {
        try {
            released.close();
        } catch (Exception e) {
            log.debug("Releasing threw: {}", e.getMessage());
        }
    }

    /**
     * Wraps the attribute finder. The wrapper calls it on its own thread. A
     * further thread hands every value of the wrapper to the state, until the
     * source is released.
     */
    private void follow(SourceStart start) {
        if (start.running().isReleased()) {
            return;
        }
        val                             origin = new Origin(this, start.attributeSubscriptionId());
        ResilientWrappedAttributeFinder wrapper;
        try {
            wrapper = new ResilientWrappedAttributeFinder(start.invocation(),
                    () -> AttributeSourceCall.invoke(origin,
                            () -> AttributeSourceCall.marked(origin,
                                    start.specification().attributeFinder().invoke(start.invocation()))),
                    start.retained());
        } catch (RuntimeException | Error failure) {
            if (connectionFailureLog.isDue()) {
                log.error(ERROR_SOURCE_NOT_ATTACHED, start.invocation().attributeName().full(), failure.getMessage(),
                        failure);
            }
            val now = now();
            step(() -> state.sourceFailed(start.attributeSubscriptionId(), start.generation(), Value.error(failure),
                    now));
            return;
        }
        start.running().attach(wrapper);
        Thread.startVirtualThread(() -> deliver(start, wrapper));
    }

    private void deliver(SourceStart start, ResilientWrappedAttributeFinder wrapper) {
        while (true) {
            Value next;
            try {
                next = wrapper.awaitNext();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                log.debug(DEBUG_DELIVERY_THREW, start.invocation().attributeName().full(), e.getMessage());
                return;
            }
            if (next == null) {
                return;
            }
            val value = next;
            val now   = now();
            step(() -> state.accept(start.attributeSubscriptionId(), start.generation(), value, now));
            // A listener notified on this thread may have left an interrupt. It is cleared, so that it
            // does not end the delivery for every subscriber of the source. A release ends the delivery
            // by closing the wrapper.
            Thread.interrupted();
        }
    }

    /**
     * Subscribes every key of a step at the repository first and takes over
     * what the repository told for all of them in one step, so that bindings
     * the repository holds from one transaction become visible together.
     */
    private void subscribe(List<KeySubscription> subscriptions) {
        if (subscriptions.isEmpty()) {
            return;
        }
        val answers = new ArrayList<Supplier<Effects>>(subscriptions.size());
        for (val subscription : subscriptions) {
            answers.add(subscribe(subscription));
        }
        step(() -> {
            val effects = new Effects();
            answers.forEach(answer -> effects.include(answer.get()));
            return effects;
        });
    }

    /**
     * Subscribes a key at the repository. A repository that fails against its
     * contract, or tells nothing, makes the invocation an error value.
     *
     * @return the step that takes over what the repository told
     */
    private Supplier<Effects> subscribe(KeySubscription subscription) {
        val               repository = attributeRepository;
        SubscribedBinding told;
        try {
            told = repository.subscribe(subscription.key());
        } catch (RuntimeException | Error failure) {
            val now   = now();
            val cause = failure instanceof RuntimeException ? failure
                    : new IllegalStateException(ERROR_REPOSITORY_FAILED.formatted(failure.getMessage()), failure);
            return () -> state.repositoryKeyFailed(subscription, Value.error(cause), now);
        }
        // The repository has subscribed the key once it answered, also with nothing. The broker knows
        // that at once, so that the subscription is taken back while other keys of the step are pending.
        step(() -> state.repositoryKeyAnswered(subscription));
        val now = now();
        if (told == null) {
            return () -> state.repositoryKeyFailed(subscription, Value.error(ERROR_REPOSITORY_TOLD_NOTHING), now);
        }
        return () -> state.repositoryKeySubscribed(subscription, told, now);
    }

    private void unsubscribe(RepositoryKey key) {
        try {
            attributeRepository.unsubscribe(key);
        } catch (RuntimeException | Error e) {
            if (unsubscribeFailureLog.isDue()) {
                log.warn(ERROR_REPOSITORY_UNSUBSCRIBE, key, e);
            }
        }
    }

    private void applyRepositoryUpdate(RepositoryUpdate update) {
        val now = now();
        step(() -> state.applyRepositoryUpdate(update, now));
    }

    /**
     * Waits for a grace period. Its end runs on a thread of its own, so that a
     * source whose release blocks does not hold up the end of any other grace
     * period. A period too long to count in nanoseconds waits for the longest
     * time that can be counted.
     */
    private void awaitGracePeriod(GraceStart grace) {
        try {
            val elapsed = gracePeriodScheduler.schedule(
                    () -> Thread.startVirtualThread(
                            () -> step(() -> state.graceElapsed(grace.attributeSubscriptionId(), grace.timer()))),
                    TimeUnit.NANOSECONDS.convert(grace.period()), TimeUnit.NANOSECONDS);
            grace.running().attach(() -> elapsed.cancel(false));
        } catch (RejectedExecutionException e) {
            // The broker was closed meanwhile, which let go of every attribute subscription.
        }
    }

    /**
     * Runs the notifications of a subscriber. On a thread that runs code of a
     * PIP they run on a thread of their own, so that the PIP is not held up by
     * an evaluation and an evaluation does not run inside the PIP.
     */
    private void requestNotification(long subscriberId) {
        if (AttributeSourceCall.active()) {
            Thread.startVirtualThread(() -> runNotifications(subscriberId));
        } else {
            runNotifications(subscriberId);
        }
    }

    private void runNotifications(long subscriberId) {
        var holdsClaim = false;
        while (true) {
            Notification notification;
            lock.lock();
            try {
                notification = state.startNotification(subscriberId, holdsClaim);
            } finally {
                lock.unlock();
            }
            if (notification == null) {
                return;
            }
            holdsClaim = true;
            val wanted = notify(subscriberId, notification);
            val now    = now();
            step(() -> state.finishNotification(subscriberId, wanted, now));
        }
    }

    /**
     * @return the attribute dependencies the listener wants from now on, or
     * {@code null} if it broke its contract and they stay as they are
     */
    private @Nullable Set<AttributeFinderInvocation> notify(long subscriberId, Notification notification) {
        Set<AttributeFinderInvocation> wanted;
        try {
            wanted = listen(notification);
        } catch (RuntimeException | Error e) {
            // Engine invariant: the listener must never throw. As a last resort this is
            // logged and survived. Nothing is thrown onto this thread, which sources share.
            if (listenerFailureLog.isDue()) {
                log.error(ERROR_LISTENER_THREW, subscriberName(subscriberId), e.getMessage(), e);
            }
            return null;
        }
        if (wanted == null || wanted.isEmpty()) {
            if (listenerFailureLog.isDue()) {
                log.error(ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_INVALID, subscriberName(subscriberId));
            }
            return null;
        }
        if (wanted.stream().anyMatch(Objects::isNull)) {
            if (listenerFailureLog.isDue()) {
                log.error(ERROR_RETURNED_ATTRIBUTE_DEPENDENCY_NULL, subscriberName(subscriberId));
            }
            return null;
        }
        return Set.copyOf(wanted);
    }

    /**
     * Calls the listener of a subscriber. The listener of a subscriber that a
     * source opened is code of that source, on whatever thread it runs, so that
     * what it opens is known to come from that source. Reading the set it
     * returns runs code of the listener as well, so it is read within the same
     * call, and a failure to read it is contained with a failure of the listener.
     */
    private @Nullable Set<AttributeFinderInvocation> listen(Notification notification) {
        val origin = notification.origin();
        if (origin == null) {
            return readListener(notification);
        }
        return AttributeSourceCall.invoke(new Origin(this, origin), () -> readListener(notification));
    }

    private static @Nullable Set<AttributeFinderInvocation> readListener(Notification notification) {
        val returned = notification.listener().onAttributeBindings(notification.bindings());
        return returned == null ? null : new HashSet<>(returned);
    }

    private @Nullable String subscriberName(long subscriberId) {
        lock.lock();
        try {
            return state.subscriberName(subscriberId);
        } finally {
            lock.unlock();
        }
    }

    private final class Subscriber implements AttributeDependenciesSubscription {
        private final long   id;
        private final String name;

        Subscriber(long id, String name) {
            this.id   = id;
            this.name = name;
        }

        @Override
        public void close() {
            step(() -> state.closeSubscriber(id));
            log.trace("Closed subscription '{}'", name);
        }
    }

    /**
     * Tied to its broker, so that {@code unload()} reaches the right catalog and
     * {@code swap()} can refuse a handle of another broker.
     */
    private final class PipHandleImpl implements PipHandle {
        private final String               pipName;
        private final LibraryDocumentation documentation;
        private final AtomicBoolean        loaded = new AtomicBoolean(true);

        PipHandleImpl(String pipName, LibraryDocumentation documentation) {
            this.pipName       = pipName;
            this.documentation = documentation;
        }

        @Override
        public String pipName() {
            return pipName;
        }

        @Override
        public boolean isLoaded() {
            return loaded.get();
        }

        @Override
        public LibraryDocumentation documentation() {
            return documentation;
        }

        @Override
        public void unload() {
            val now = now();
            step(() -> {
                if (!catalog.remove(this)) {
                    return new Effects();
                }
                loaded.set(false);
                return state.catalogChanged(now);
            });
        }

        PolicyInformationPointAttributeBroker broker() {
            return PolicyInformationPointAttributeBroker.this;
        }

        @Override
        public String toString() {
            return "PipHandle[" + pipName + (loaded.get() ? "" : " unloaded") + "]";
        }
    }
}
