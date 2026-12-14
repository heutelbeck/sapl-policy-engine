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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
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
import io.sapl.api.shared.BlankText;
import io.sapl.api.stream.EngineThreads;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.pip.AttributeSourceCall.Origin;
import io.sapl.attributes.broker.pip.BrokerState.Effects;
import io.sapl.attributes.broker.pip.BrokerState.GraceStart;
import io.sapl.attributes.broker.pip.BrokerState.NotComparable;
import io.sapl.attributes.broker.pip.BrokerState.Notification;
import io.sapl.attributes.broker.pip.BrokerState.Opened;
import io.sapl.attributes.broker.pip.BrokerState.PdpIdInInstance;
import io.sapl.attributes.broker.pip.BrokerState.SourceStart;
import io.sapl.attributes.repository.AttributeAddress;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.attributes.repository.AttributeValue;
import io.sapl.attributes.repository.AttributeValue.Unavailable;
import io.sapl.documentation.LibraryDocumentationExtractor;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.attributes.broker.EvaluationLoop.guardingTheStack;

/**
 * In-memory {@link AttributeBroker} backed by a catalog of Policy Information
 * Points that can change at runtime, with an optional {@link
 * AttributeRepositoryRegistry} whose attribute repository instances serve
 * the invocations that no PIP serves.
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
 * attribute dependencies. It changes only in state transitions that run under
 * the one lock of the broker and that call no code of a PIP or of a subscriber.
 * Each state transition returns what has to happen outside. At its end, still
 * under the lock, this class hands over the subscriptions and unsubscriptions
 * at the attribute repository, so that they reach the repository in the order
 * of the state transitions. Handing over only queues a job of the repository.
 * After it has released the lock, this class carries out the rest: it calls
 * attribute finders and follows their wrappers, waits for grace periods and
 * notifies subscribers. What comes back from outside is a state transition
 * again. So nobody ever waits for somebody else while holding the lock, and
 * {@link #open} returns without waiting for a source.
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
 * state transition that replaces it. Its last attribute binding stays until the new source
 * delivers.
 * <p>
 * The broker registers as the listener of the attribute repository. It
 * subscribes the address of every attribute subscription the repository
 * serves, each address once, and takes the subscription back when the last
 * attribute subscription that needs the address is gone. The addresses one
 * state transition needs are subscribed together, so their answer holds the
 * values of one moment. An attribute repository instance applies its jobs in
 * one order and tells every answer and every change at its place in that
 * order. Nothing orders the jobs of two instances. The broker takes
 * over each of them in the order it was told, in one state transition, and
 * notifies subscribers on threads of their own, so that an evaluation never
 * holds up the repository. All attribute bindings of one change are in place
 * within one state transition, and a notification captures its attribute
 * bindings within one state transition. So no notification can capture only
 * half of a transaction of the repository, and an attribute that a policy
 * discovers late never stands beside a value it was never bound together with.
 * The broker takes over a value of the repository only if the value a policy
 * sees changes: an absent value and an explicit UNDEFINED are the same to it.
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

    static final String ERROR_ATTRIBUTE_DEPENDENCY_NULL               = "An attribute dependency must not be null.";
    static final String ERROR_ATTRIBUTE_DEPENDENCY_TOO_DEEP           = "An attribute dependency is nested too deeply for the attribute broker to take it up.";
    static final String ERROR_CLOCK_FAILED                            = "The clock of the attribute broker failed (engine invariant: reading the time must never throw). Observations are recorded at the epoch: {}";
    static final String ERROR_HANDLE_NOT_LOADED                       = "Cannot swap PIP: handle for '%s' is not currently loaded.";
    static final String ERROR_LISTENER_THREW                          = "The listener of subscription {} threw, which it must never do. This update is ignored: {}";
    static final String ERROR_NOTIFICATION_FAILED                     = "The attribute broker failed to take over the attribute dependencies of subscription {}. They stay as they were: {}";
    static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_INVALID = "The listener of subscription {} returned no attribute dependencies, which it must never do. This update is ignored and the attribute dependencies stay as they are.";
    static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCY_NULL      = "The listener of subscription {} returned an attribute dependency that is null, which it must never do. This update is ignored and the attribute dependencies stay as they are.";
    static final String ERROR_SOURCE_NOT_ATTACHED                     = "Could not attach the source of attribute '{}' (engine invariant: attaching a source must never throw). Its subscribers observe an error value: {}";
    static final String WARN_NO_INSTANCE                              = "An attribute of the PDP id {} is unavailable, since it gets no attribute repository instance: {}";
    static final String WARN_NOT_COMPARABLE                           = "The attribute '{}' was asked for with an entity or an argument nested too deeply to be compared with another one, so its subscriber observes an error value. The value comes from the attribute '{}'.";
    static final String WARN_NOT_COMPARABLE_OF_UNKNOWN_ORIGIN         = "The attribute '{}' was asked for with an entity or an argument nested too deeply to be compared with another one, so its subscriber observes an error value.";

    private static final String DEBUG_DELIVERY_THREW = "Reading the wrapper of attribute '{}' threw: {}";

    // Fair, so that state transitions run in the order they were asked for.
    private final ReentrantLock lock    = new ReentrantLock(true);
    private final PipCatalog    catalog = new PipCatalog();
    private final BrokerState   state;

    private final ScheduledExecutorService              gracePeriodScheduler;
    private final @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry;
    private final InstantSource                         timestampSource;

    // What the repository told and the broker has not taken over yet, in the order it was told.
    private final Queue<Supplier<Effects>> told         = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean            isTakingOver = new AtomicBoolean();

    private final LogThrottle connectionFailureLog = new LogThrottle();
    private final LogThrottle clockFailureLog      = new LogThrottle();
    private final LogThrottle listenerFailureLog   = new LogThrottle();
    private final LogThrottle noInstanceLog        = new LogThrottle();
    private final LogThrottle notComparableLog     = new LogThrottle();

    /** No attribute repository instances. */
    public PolicyInformationPointAttributeBroker() {
        this(null);
    }

    /**
     * Constructs a broker with attribute repository instances. An invocation
     * that has no matching PIP is served by the instance it names, or by the
     * default instance of the registry if it names none. The broker registers
     * as the one listener of the registry. It does not close the registry.
     * <p>
     * How long an attribute subscription stays open after its last attribute
     * dependency is gone is an option of its invocation,
     * {@link io.sapl.api.attributes.AttributeOptions#gracePeriod()}.
     *
     * @param attributeRepositoryRegistry the attribute repository instances
     * that serve invocations with no matching PIP. {@code null} means
     * subscribers see UNDEFINED for such invocations.
     * @throws IllegalStateException if the registry has a listener already
     */
    public PolicyInformationPointAttributeBroker(@Nullable AttributeRepositoryRegistry attributeRepositoryRegistry) {
        this(attributeRepositoryRegistry, InstantSource.system());
    }

    /**
     * As
     * {@link #PolicyInformationPointAttributeBroker(AttributeRepositoryRegistry)},
     * with an explicit clock for the timestamps of attribute bindings. The clock
     * is read when a value arrives at the broker, so the timestamp is the time
     * the value arrived, not the time a subscriber captured it.
     *
     * @param attributeRepositoryRegistry the attribute repository instances
     * that serve invocations with no matching PIP. {@code null} means
     * subscribers see UNDEFINED for such invocations.
     * @param timestampSource clock for the timestamps of attribute bindings
     * @throws IllegalStateException if the registry has a listener already
     */
    public PolicyInformationPointAttributeBroker(@Nullable AttributeRepositoryRegistry attributeRepositoryRegistry,
            @NonNull InstantSource timestampSource) {
        this.attributeRepositoryRegistry = attributeRepositoryRegistry;
        this.timestampSource             = timestampSource;
        val defaultRepositoryName = attributeRepositoryRegistry == null ? null
                : attributeRepositoryRegistry.defaultRepositoryName();
        this.state = new BrokerState(defaultRepositoryName, catalog::resolve);
        val scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            val thread = EngineThreads.virtual().unstarted(runnable);
            thread.setName("PolicyInformationPointAttributeBroker-grace-period");
            return thread;
        });
        scheduler.setRemoveOnCancelPolicy(true);
        this.gracePeriodScheduler = scheduler;
        if (attributeRepositoryRegistry != null) {
            attributeRepositoryRegistry.registerListener(this::repositoryChanged);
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
        log.debug("Loading PIP '{}' from class {}.", namespace, pipInstance.getClass().getName());
        val specs  = PipCatalog.extractSpecs(pipInstance, namespace);
        val handle = new PipHandleImpl(namespace,
                LibraryDocumentationExtractor.extractPolicyInformationPoint(pipInstance.getClass()));
        val now    = now();
        transition(() -> {
            catalog.check(namespace, specs, null);
            catalog.add(handle, specs);
            return state.catalogChanged(now);
        });
        log.debug("Loaded PIP '{}' with {} attribute(s).", namespace, specs.size());
        return handle;
    }

    /**
     * Replaces a loaded PIP by another one in one state transition. Every attribute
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
        log.debug("Swapping PIP '{}' -> '{}' (new class {}).", existingHandle.pipName(), namespace,
                newInstance.getClass().getName());
        val specs     = PipCatalog.extractSpecs(newInstance, namespace);
        val newHandle = new PipHandleImpl(namespace,
                LibraryDocumentationExtractor.extractPolicyInformationPoint(newInstance.getClass()));
        val now       = now();
        transition(() -> {
            if (!catalog.contains(existingHandle)) {
                throw new PipLoadException(ERROR_HANDLE_NOT_LOADED.formatted(existingHandle.pipName()));
            }
            catalog.check(namespace, specs, existingHandle);
            catalog.remove(existingHandle);
            existingHandle.loaded.set(false);
            catalog.add(newHandle, specs);
            return state.catalogChanged(now);
        });
        log.debug("Swapped PIP '{}' for '{}'.", existingHandle.pipName(), namespace);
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
        if (BlankText.isBlank(authorizationSubscriptionId)) {
            throw new IllegalArgumentException(ERROR_AUTHORIZATION_SUBSCRIPTION_ID_BLANK);
        }
        val initialDependencies = takenUp(initialAttributeDependencies);
        if (initialDependencies.isEmpty()) {
            throw new IllegalArgumentException(ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY);
        }
        if (initialDependencies.contains(null)) {
            throw new IllegalArgumentException(ERROR_ATTRIBUTE_DEPENDENCY_NULL);
        }
        val    origin = originOnThisThread();
        val    now    = now();
        Opened opened;
        lock.lock();
        try {
            opened = state.open(authorizationSubscriptionId, initialDependencies, listener, origin, now);
            handOverToRepository(opened.effects());
        } finally {
            lock.unlock();
        }
        carryOut(opened.effects());
        takeOverWhatTheRepositoryTold();
        return new Subscriber(opened.subscriberId(), authorizationSubscriptionId);
    }

    @Override
    public void close() {
        transition(state::close);
        gracePeriodScheduler.shutdownNow();
    }

    /**
     * Takes the initial attribute dependencies into a set of the broker. Its
     * hash of an invocation nested too deeply overflows the stack, which is
     * refused before anything changes.
     */
    private static Set<AttributeFinderInvocation> takenUp(Set<AttributeFinderInvocation> attributeDependencies) {
        try {
            return guardingTheStack(() -> new LinkedHashSet<>(attributeDependencies));
        } catch (IllegalStateException overflow) {
            throw new IllegalArgumentException(ERROR_ATTRIBUTE_DEPENDENCY_TOO_DEEP, overflow);
        }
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

    /**
     * Runs one state transition and carries out what it leads to, then takes
     * over what the repository told on this thread while the state transition
     * handed over to it.
     */
    private void transition(Supplier<Effects> transition) {
        carryOut(transitionUnderLock(transition));
        takeOverWhatTheRepositoryTold();
    }

    /**
     * Runs one state transition under the lock and hands over its subscriptions
     * at the repository before the lock is released.
     *
     * @return what is carried out outside the lock
     */
    private Effects transitionUnderLock(Supplier<Effects> transition) {
        lock.lock();
        try {
            val effects = transition.get();
            handOverToRepository(effects);
            return effects;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Takes back what the state transition let go of, then subscribes what it
     * needs, in one subscription. The repository takes the addresses of one PDP
     * id in one attribute repository instance at a time. A change of the catalog
     * can move addresses of several of them at once, so their subscription is
     * handed over in one part for each.
     * The state takes each part of the answer as it comes, since it binds every
     * address on its own.
     */
    private void handOverToRepository(Effects effects) {
        val registry = attributeRepositoryRegistry;
        if (registry == null) {
            return;
        }
        effects.unsubscribe.forEach((pdpIdInInstance, addresses) -> {
            // What got no instance when it was subscribed is subscribed nowhere.
            if (!addresses.isEmpty() && registry.repositoryFor(pdpIdInInstance.pdpId(),
                    pdpIdInInstance.attributeRepository()) instanceof Registered registered) {
                registered.repository().unsubscribe(pdpIdInInstance.pdpId(), Set.copyOf(addresses));
            }
        });
        val subscription = effects.subscription;
        effects.subscribe.forEach((pdpIdInInstance, addresses) -> {
            if (!addresses.isEmpty()) {
                subscribe(registry, subscription, pdpIdInInstance, Set.copyOf(addresses));
            }
        });
    }

    /**
     * Subscribes addresses at the instance their PDP id may use under the
     * name. If it gets none, every address is unavailable for the reason the
     * registry gives.
     */
    private void subscribe(AttributeRepositoryRegistry registry, long subscription, PdpIdInInstance pdpIdInInstance,
            Set<AttributeAddress> addresses) {
        val pdpId = pdpIdInInstance.pdpId();
        switch (registry.repositoryFor(pdpId, pdpIdInInstance.attributeRepository())) {
        case Registered registered -> registered.repository().subscribe(pdpId, addresses,
                answer -> repositoryAnswered(subscription, pdpIdInInstance, answer));
        case None(var reason)      -> {
            if (noInstanceLog.isDue()) {
                log.warn(WARN_NO_INSTANCE, pdpId, reason);
            }
            val unavailable = new Unavailable(Value.error(reason));
            val answer      = new HashMap<AttributeAddress, AttributeValue>();
            addresses.forEach(address -> answer.put(address, unavailable));
            repositoryAnswered(subscription, pdpIdInInstance, answer);
        }
        }
    }

    private void carryOut(Effects effects) {
        effects.notComparable.forEach(this::logNotComparable);
        effects.released.forEach(PolicyInformationPointAttributeBroker::release);
        effects.start.forEach(this::follow);
        effects.grace.forEach(this::awaitGracePeriod);
        effects.notify.forEach(this::requestNotification);
    }

    /** Names the attributes, never the value, which is too large to log. */
    private void logNotComparable(NotComparable notComparable) {
        if (!notComparableLog.isDue()) {
            return;
        }
        if (notComparable.producedBy() == null) {
            log.warn(WARN_NOT_COMPARABLE_OF_UNKNOWN_ORIGIN, notComparable.attribute());
        } else {
            log.warn(WARN_NOT_COMPARABLE, notComparable.attribute(), notComparable.producedBy());
        }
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
            transition(() -> state.sourceFailed(start.attributeSubscriptionId(), start.generation(),
                    Value.error(failure), now));
            return;
        }
        start.running().attach(wrapper);
        EngineThreads.startVirtual(() -> deliver(start, wrapper));
    }

    private void deliver(SourceStart start, ResilientWrappedAttributeFinder wrapper) {
        while (true) {
            Value next;
            try {
                next = wrapper.awaitNext();
            } catch (InterruptedException e) {
                // A release ends the delivery by closing the wrapper, never by an interrupt.
                if (start.running().isReleased()) {
                    return;
                }
                continue;
            } catch (RuntimeException e) {
                log.debug(DEBUG_DELIVERY_THREW, start.invocation().attributeName().full(), e.getMessage());
                return;
            }
            if (next == null) {
                return;
            }
            val value = next;
            val now   = now();
            transition(() -> state.accept(start.attributeSubscriptionId(), start.generation(), value, now));
        }
    }

    private void repositoryAnswered(long subscription, PdpIdInInstance pdpIdInInstance,
            Map<AttributeAddress, AttributeValue> answer) {
        val now = now();
        tell(() -> state.repositoryAnswered(subscription, pdpIdInInstance, answer, now));
    }

    private void repositoryChanged(String attributeRepository, String pdpId,
            Map<AttributeAddress, AttributeValue> changes) {
        val now = now();
        tell(() -> state.repositoryChanged(new PdpIdInInstance(attributeRepository, pdpId), changes, now));
    }

    /**
     * Takes over what the repository tells, an answer or a change, in the order
     * it tells it. What it tells on the thread of a state transition that hands
     * over to it is taken over once that state transition is done.
     */
    private void tell(Supplier<Effects> transition) {
        told.add(transition);
        if (!lock.isHeldByCurrentThread()) {
            takeOverWhatTheRepositoryTold();
        }
    }

    /**
     * Takes over everything the repository told, one state transition each,
     * unless a thread does already: that one takes over what is told meanwhile
     * as well. What a state transition leads to is carried out on a thread of
     * its own, so that no evaluation holds up the repository.
     */
    private void takeOverWhatTheRepositoryTold() {
        while (!told.isEmpty() && isTakingOver.compareAndSet(false, true)) {
            try {
                for (var next = told.poll(); next != null; next = told.poll()) {
                    val effects = transitionUnderLock(next);
                    if (!effects.isEmptyOutsideTheLock()) {
                        EngineThreads.startVirtual(() -> carryOut(effects));
                    }
                }
            } finally {
                isTakingOver.set(false);
            }
        }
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
                    () -> EngineThreads.startVirtual(
                            () -> transition(() -> state.graceElapsed(grace.attributeSubscriptionId(), grace.timer()))),
                    TimeUnit.NANOSECONDS.convert(grace.period()), TimeUnit.NANOSECONDS);
            grace.running().attach(() -> elapsed.cancel(false));
        } catch (RejectedExecutionException e) {
            // The broker was closed meanwhile, which let go of every attribute subscription.
        }
    }

    /**
     * Runs the notifications of a subscriber on a thread of its own. The thread
     * that asked for them, of a PIP, of the repository or of an evaluation, is
     * never held up by a listener, and a listener that does not return holds up
     * only its own subscriber. The request carries the claim on the
     * notifications, so a subscriber has one such thread at a time.
     */
    private void requestNotification(long subscriberId) {
        EngineThreads.startVirtual(() -> runNotifications(subscriberId));
    }

    private void runNotifications(long subscriberId) {
        while (true) {
            Notification notification;
            lock.lock();
            try {
                notification = state.startNotification(subscriberId);
            } finally {
                lock.unlock();
            }
            if (notification == null) {
                return;
            }
            val wanted = notify(subscriberId, notification);
            val now    = now();
            finishNotification(subscriberId, wanted, now);
        }
    }

    /**
     * Takes over the attribute dependencies a listener returned. Should that
     * fail, even by an overflow of the stack, the notifications of the
     * subscriber still go on, so that it is not left without the next one.
     */
    private void finishNotification(long subscriberId, @Nullable Set<AttributeFinderInvocation> wanted, Instant now) {
        try {
            transition(() -> guardingTheStack(() -> state.finishNotification(subscriberId, wanted, now)));
        } catch (RuntimeException e) {
            if (listenerFailureLog.isDue()) {
                log.error(ERROR_NOTIFICATION_FAILED, subscriberName(subscriberId), e.getMessage(), e);
            }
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
            // logged and survived, so the further notifications of the subscriber still run.
            if (listenerFailureLog.isDue()) {
                log.error(ERROR_LISTENER_THREW, subscriberName(subscriberId), e.getMessage(), e);
            }
            return null;
        } finally {
            // An interrupt the listener left is cleared, so that it does not reach the next
            // notification of the subscriber, which runs on this thread.
            Thread.interrupted();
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
            transition(() -> state.closeSubscriber(id));
            log.trace("Closed subscription '{}'.", name);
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
            transition(() -> {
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
