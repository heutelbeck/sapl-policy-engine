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

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.AttributeOptions;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.api.shared.Match;
import io.sapl.api.stream.Stream;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeRepository;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.attributes.broker.CoalescingRunner;
import io.sapl.attributes.broker.repository.RepositoryState;
import io.sapl.documentation.LibraryDocumentationExtractor;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import static io.sapl.api.shared.NameValidator.requireValidLibraryName;
import static io.sapl.compiler.util.KeywordValidator.requireNoKeyword;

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
 * The source of an {@link AttributeSubscription} is selected when it is created
 * and changed in place when PIPs are loaded, swapped or unloaded. A PIP that
 * serves the invocation is its exclusive source. Otherwise the attribute
 * repository is the source, as a {@link RepositorySource}. Without an attribute
 * repository the attribute subscription has no source and is UNDEFINED. The PIP
 * is authoritative for its invocations. An UNDEFINED of a PIP stays UNDEFINED
 * and is never replaced by a value of the attribute repository.
 * <p>
 * Selecting a source and connecting it have distinct lifetimes. A change of the
 * catalog selects a source for every affected attribute subscription under the
 * broker lock. The new source is prepared outside the lock and becomes the
 * source only while its selection is still the current one. Until then the
 * previous source serves the subscribers. When a PIP takes the place of another
 * source, the last attribute binding stays until the new PIP delivers a value.
 * A subscriber of an unloaded PIP keeps its attribute dependency. It is served
 * by the attribute repository, or it is UNDEFINED when no repository is
 * configured.
 * <p>
 * An open registers all attribute dependencies before it calls an attribute
 * finder or registers at the repository. Subscribers with compatible
 * invocations share one connection. A normal open waits until its initial
 * attribute dependencies are connected before it returns. A notification that
 * adds attribute dependencies does not wait for their connection, so an update
 * of a delivered attribute binding can make them unnecessary again. Code of a
 * source may open subscriptions of its own. If it would wait for a connection
 * that waits for this source in turn, the wait is refused as a cyclic attribute
 * dependency. A notification that is requested on the stack of a source runs on
 * an independent thread.
 * <p>
 * The attribute repository is observed once per PDP id that has attribute
 * subscriptions. Every update supplies a complete {@link RepositoryState}. The
 * broker ignores updates of observations it has closed and states that are not
 * newer than the one it holds. Under the broker lock it binds every affected
 * attribute subscription from the new state, including those that differ only
 * in their options or in asking for a fresh one. Capturing the attribute
 * bindings of a subscriber uses the same lock. So no notification can capture
 * only half of an atomic update of the repository. Notifications are requested
 * after binding, outside the lock. A notification may capture an even newer
 * state if updates coalesce. The thread that expires values in the repository
 * requests notifications asynchronously, so that it can go on to later
 * expiries.
 * <p>
 * An attribute subscription that is new at the repository is bound from the
 * complete state the broker holds. All bound keys are compared with every new
 * state, because notifications can skip intermediate states and a change in an
 * earlier state still matters. A value that is published again is a new
 * attribute binding. A key that did not change keeps its attribute binding and
 * its timestamp. The timestamp is the time of observation, not the identity of
 * a transaction of the repository.
 * <p>
 * Each subscriber has its own {@link CoalescingRunner}, which serializes its
 * notifications without a dedicated thread. The attribute bindings are captured
 * anew before each notification, and whether a notification is needed is
 * checked again at capture. The first attribute bindings of newly added
 * attribute dependencies are collected together. An update of an attribute
 * binding that was already delivered to this subscriber can cause a
 * notification while new attribute dependencies are still unbound. The
 * subscriber must evaluate from the root and report an incomplete result when
 * the attribute bindings do not suffice. The identity of an attribute binding
 * tells an accepted value from one that a notification has already captured,
 * also when value and time are equal. It is private to the broker and no part
 * of the equality of policy values. A key that is absent in an available state
 * of the repository is a bound {@link Value#UNDEFINED}. An unavailable state is
 * an error value.
 * <p>
 * Attribute subscriptions are shared by invocation key, not by attribute name
 * alone. An invocation that asks for a fresh one gets a new attribute
 * subscription instead of an existing one. A later invocation that does not ask
 * for a fresh one can share it. Fresh is not an exclusive lease and no
 * transaction boundary. Keeping the first value of a head attribute finder
 * belongs to the evaluation, not to this broker. An attribute subscription
 * without subscribers stays open for its grace period, so that a new subscriber
 * can share it without connecting the source again.
 *
 * @since 4.1.0
 */
@Slf4j
public final class PolicyInformationPointAttributeBroker implements AttributeBroker {

    static final String ERROR_ANNOTATION_MISSING                      = "PIP class %s is not annotated with @PolicyInformationPoint.";
    static final String ERROR_ATTRIBUTE_DEPENDENCIES_NOT_APPLIED      = "Subscription {} could not apply the attribute dependencies of a notification (engine invariant: reconciling them must never throw): {}";
    static final String ERROR_BROKER_CLOSED                           = "Cannot open a subscription: the attribute broker is closed.";
    static final String ERROR_CATALOG_INVARIANT                       = "Catalog invariant violated. Multiple exact matches for '{}'. Falling back to UNDEFINED or repository. The collision rule should have prevented this. Indicates an engine bug.";
    static final String ERROR_CLOCK_FAILED                            = "The clock of the attribute broker failed (engine invariant: reading the time must never throw). Observations are recorded at the epoch: {}";
    static final String ERROR_CYCLIC_ATTRIBUTE_DEPENDENCY             = "Cyclic attribute dependency detected: attaching an attribute source waits for its own attachment.";
    static final String ERROR_HANDLE_NOT_LOADED                       = "Cannot swap PIP: handle for '%s' is not currently loaded.";
    static final String ERROR_LISTENER_THREW                          = "The listener of subscription {} threw, which it must never do. This update is ignored: {}";
    static final String ERROR_LOAD_PROCESSOR_FAILED                   = "Failed to register PIP '%s': %s";
    static final String ERROR_REPOSITORY_CLOSE                        = "Failed to close the repository observation for '{}'.";
    static final String ERROR_REPOSITORY_FAILED                       = "The attribute repository failed: %s";
    static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_INVALID = "The listener of subscription {} returned no attribute dependencies, which it must never do. This update is ignored and the current attribute dependencies are kept.";
    static final String ERROR_SOURCE_NOT_ATTACHED                     = "Could not attach the source of attribute '{}' (engine invariant: attaching a source must never throw). Its subscribers observe an error value: {}";
    static final String ERROR_SPEC_COLLISION                          = "Cannot register PIP '%s': attribute '%s' (parameter shape %s) collides with already-registered PIP '%s'.";

    private static final long LOG_INTERVAL_NANOS = Duration.ofMinutes(1).toNanos();

    private final ReentrantLock                                               lock                               = new ReentrantLock(
            true);
    private final Map<PipHandleImpl, List<AttributeFinderSpecification>>      handleSpecs                        = new LinkedHashMap<>();
    private final Map<AttributeFinderInvocation, List<AttributeSubscription>> attributeSubscriptionsByInvocation = new HashMap<>();
    // The current attempt, even when two successive changes choose the same provider.
    private final Map<AttributeSubscription, SourceChange> changingSources = new HashMap<>();
    private final Map<AttributeSubscription, GracePeriod>  gracePeriods    = new HashMap<>();
    private final Map<String, Subscriber>                  subscribers     = new HashMap<>();

    // Only blocked threads wait for a pending connection. No user code runs under the broker lock when it completes.
    private final Map<AttributeSubscription, PendingConnection> pendingConnections = new IdentityHashMap<>();

    private record DependencyChanges(
            List<AttributeSubscription> toClose,
            Map<AttributeSubscription, PendingConnection> pendingConnections,
            boolean needsNotification) {}

    /**
     * An attachment that a thread can wait for while its owner finishes it. The
     * owner is set under the broker lock before anyone can wait for it.
     */
    private abstract static class Attachment {
        @Nullable
        Thread owner;
    }

    private static final class PendingConnection extends Attachment {
        final CompletableFuture<@Nullable RuntimeException> ready = new CompletableFuture<>();
        boolean                                             claimed;
    }

    // The attachment each waiting thread waits for. Guarded by the broker lock.
    private final Map<Thread, Attachment> waitingFor = new HashMap<>();

    private final Map<String, RepositoryObservation> repositoryObservations = new HashMap<>();

    private final ScheduledExecutorService      gracePeriodScheduler;
    private final @Nullable AttributeRepository attributeRepository;
    private final InstantSource                 timestampSource;

    private final LogThrottle connectionFailureLog = new LogThrottle();
    private final LogThrottle clockFailureLog      = new LogThrottle();

    // Set in close(). Guards open() and the start of grace periods.
    private volatile boolean closed = false;

    /** No attribute repository. */
    public PolicyInformationPointAttributeBroker() {
        this(null);
    }

    /**
     * Constructs a broker with an attribute repository. Invocations that have no matching PIP
     * are served by {@code attributeRepository}
     * (typically an
     * {@link io.sapl.attributes.broker.repository.InMemoryAttributeRepository}).
     * PIP-served invocations
     * are served exclusively by the PIP. Runtime UNDEFINED from a PIP is propagated
     * as UNDEFINED, never silently
     * replaced by the attribute repository's value. Routing is decided once when an attribute
     * subscription is created and re-evaluated
     * only on catalog mutations ({@link #load}, {@link #swap},
     * {@link PipHandle#unload}).
     * <p>
     * How long an attribute subscription stays open after its last attribute
     * dependency is gone is an option of its invocation,
     * {@link io.sapl.api.attributes.AttributeOptions#gracePeriod()}.
     *
     * @param attributeRepository
     * repository that serves invocations with no matching PIP. {@code null} means
     * subscribers see UNDEFINED
     * for unmatched invocations.
     */
    public PolicyInformationPointAttributeBroker(@Nullable AttributeRepository attributeRepository) {
        this(attributeRepository, InstantSource.system());
    }

    /**
     * As {@link #PolicyInformationPointAttributeBroker(AttributeRepository)}, with
     * an explicit clock for the timestamps of attribute bindings. The clock is read
     * when an attribute subscription accepts a value, so the timestamp is the time
     * the value arrived, not the time a subscriber captured it.
     *
     * @param attributeRepository repository that serves invocations with no
     * matching PIP. {@code null} means subscribers see UNDEFINED for such
     * invocations.
     * @param timestampSource clock for the timestamps of attribute bindings
     */
    public PolicyInformationPointAttributeBroker(@Nullable AttributeRepository attributeRepository,
            @NonNull InstantSource timestampSource) {
        this.attributeRepository = attributeRepository;
        this.timestampSource     = timestampSource;
        val scheduler = new ScheduledThreadPoolExecutor(1, runnable -> {
            val thread = Thread.ofVirtual().unstarted(runnable);
            thread.setName("PolicyInformationPointAttributeBroker-grace-period");
            return thread;
        });
        scheduler.setRemoveOnCancelPolicy(true);
        this.gracePeriodScheduler = scheduler;
    }

    /**
     * Loads the given PIP instance and registers all of its annotated attribute
     * methods. Atomic: either every spec the
     * instance contributes is registered and a handle is returned, or the call
     * throws {@link PipLoadException} and the
     * catalog is unchanged.
     *
     * @param pipInstance
     * a fully-constructed PIP instance whose class is annotated with
     * {@link PolicyInformationPoint}
     *
     * @return a handle the caller may use to unload or swap this PIP
     *
     * @throws PipLoadException
     * if the class is not annotated, if its declared name is not a single
     * identifier, if any annotated method has an invalid signature, or if any of
     * the instance's specs collides with an already-registered spec
     */
    public PipHandle load(@NonNull Object pipInstance) {
        val namespace = readNamespace(pipInstance);
        log.debug("Loading PIP '{}' from class {}", namespace, pipInstance.getClass().getName());

        val newSpecs      = extractSpecs(pipInstance, namespace);
        val documentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(pipInstance.getClass());

        PipHandleImpl      handle;
        List<SourceChange> promotions;
        lock.lock();

        try {
            checkCollisions(namespace, newSpecs, null);
            handle = new PipHandleImpl(namespace, documentation);
            handleSpecs.put(handle, List.copyOf(newSpecs));
            promotions = selectChanges(Map.of(), List.of());
            log.debug("Loaded PIP '{}' with {} attribute(s)", namespace, newSpecs.size());
        } finally {

            lock.unlock();

        }
        promotions.forEach(this::applyChange);
        return handle;
    }

    private record SourceChange(
            AttributeSubscription attributeSubscription,
            @Nullable AttributeFinderSpecification desired) {}

    /**
     * Caller holds the broker lock. A later change follows the desired catalog entry even
     * while an earlier change is still under way. An unrelated load leaves a selected PIP alone.
     */
    private List<SourceChange> selectChanges(Map<AttributeFinderSpecification, AttributeFinderSpecification> swapped,
            List<AttributeFinderSpecification> evicted) {
        val changes = new ArrayList<SourceChange>();
        for (val attributeSubscription : allAttributeSubscriptions()) {
            val prior    = changingSources.get(attributeSubscription);
            val selected = prior == null ? attributeSubscription.sourceSpec() : prior.desired();
            val desired  = desiredSource(attributeSubscription, selected, swapped, evicted);
            if (desired == selected) {
                continue;
            }
            if (desired == attributeSubscription.sourceSpec()
                    && !pendingConnections.containsKey(attributeSubscription)) {
                changingSources.remove(attributeSubscription);
            } else {
                val change = new SourceChange(attributeSubscription, desired);
                changingSources.put(attributeSubscription, change);
                changes.add(change);
            }
        }
        return changes;
    }

    private @Nullable AttributeFinderSpecification desiredSource(AttributeSubscription attributeSubscription,
            @Nullable AttributeFinderSpecification selected,
            Map<AttributeFinderSpecification, AttributeFinderSpecification> swapped,
            List<AttributeFinderSpecification> evicted) {
        if (selected == null) {
            return resolve(attributeSubscription.invocation()).orElse(null);
        }
        val replacement = swapped.get(selected);
        if (replacement != null || evicted.contains(selected)) {
            return replacement;
        }
        return selected;
    }

    /**
     * Prepares the desired source outside the broker lock and makes it the source
     * of the attribute subscription, if the change is still the current one.
     */
    private void applyChange(SourceChange change) {
        val     attributeSubscription = change.attributeSubscription();
        val     invocation            = attributeSubscription.invocation();
        val     desired               = change.desired();
        Source  next                  = null;
        Instant observedAt            = null;
        Source  previous;
        try {
            if (desired != null) {
                next = new PipSource(attributeSubscription, desired, wrappedAttributeFinder(desired, invocation, true));
            } else if (attributeRepository != null) {
                next = new RepositorySource(attributeSubscription, this);
                next.start();
            } else {
                next       = NoSource.INSTANCE;
                observedAt = observationTimeOrEpoch();
            }
            previous = changeSource(change, next, observedAt);
        } catch (RuntimeException failure) {
            if (next != null) {
                release(next);
            }
            connectionFailed(attributeSubscription, null, change, failure);
            return;
        }
        if (previous == null) {
            release(next);
            return;
        }
        attributeSubscription.start();
        release(previous);
        requestNotifications(attributeSubscription);
        reclaimIfOrphaned(attributeSubscription);
    }

    /**
     * Atomically replaces the attribute finders registered by {@code oldHandle}
     * with those of {@code newInstance}. An attribute subscription whose source was
     * an attribute finder of {@code oldHandle} gets the attribute finder of the
     * same name and shape of {@code newInstance} as its source. Its attribute
     * binding stays until the new source delivers a value. An attribute finder of
     * {@code oldHandle} without a match in {@code newInstance} is removed. Its
     * attribute subscriptions are served by the attribute repository when one is
     * configured. Otherwise their subscribers observe {@link Value#UNDEFINED} until
     * a matching PIP is loaded. An attribute finder that is new in {@code
     * newInstance} becomes the source of every attribute subscription that now
     * resolves to it, exactly as with {@link #load}, and serves future invocations.
     * <p>
     * Atomic: either the swap completes or the call throws and the catalog still
     * reflects {@code oldHandle}.
     *
     * @param oldHandle the handle to replace (must currently be loaded)
     * @param newInstance the new PIP instance
     *
     * @return a new handle for {@code newInstance}. {@code oldHandle} is marked
     * unloaded.
     *
     * @throws PipLoadException on the same conditions as {@link #load}, plus when
     * {@code oldHandle} is not currently loaded
     */
    public PipHandle swap(@NonNull PipHandle oldHandle, @NonNull Object newInstance) {
        if (!(oldHandle instanceof PipHandleImpl existingHandle) || existingHandle.broker() != this) {
            throw new PipLoadException(ERROR_HANDLE_NOT_LOADED.formatted(oldHandle.pipName()));
        }
        val newNamespace = readNamespace(newInstance);
        log.debug("Swapping PIP '{}' -> '{}' (new class {})", existingHandle.pipName(), newNamespace,
                newInstance.getClass().getName());

        val newSpecs         = extractSpecs(newInstance, newNamespace);
        val newDocumentation = LibraryDocumentationExtractor.extractPolicyInformationPoint(newInstance.getClass());

        SwapPlan           plan;
        PipHandleImpl      newHandle;
        List<SourceChange> changes;
        lock.lock();

        try {
            val oldSpecs = handleSpecs.get(existingHandle);
            if (oldSpecs == null || !existingHandle.loaded.get()) {
                throw new PipLoadException(ERROR_HANDLE_NOT_LOADED.formatted(existingHandle.pipName()));
            }
            checkCollisions(newNamespace, newSpecs, oldSpecs);

            plan = buildSwapPlan(oldSpecs, newSpecs);

            handleSpecs.remove(existingHandle);
            existingHandle.loaded.set(false);
            newHandle = new PipHandleImpl(newNamespace, newDocumentation);
            handleSpecs.put(newHandle, List.copyOf(newSpecs));

            changes = selectChanges(plan.swapped, plan.evictedOnly);
        } finally {

            lock.unlock();

        }

        changes.forEach(this::applyChange);

        log.debug("Swapped PIP '{}': {} attribute(s) rebound, {} evicted, {} added", newNamespace, plan.swapped.size(),
                plan.evictedOnly.size(), plan.addedOnly.size());
        return newHandle;
    }

    private static SwapPlan buildSwapPlan(List<AttributeFinderSpecification> oldSpecs,
            List<AttributeFinderSpecification> newSpecs) {
        val swapped     = new LinkedHashMap<AttributeFinderSpecification, AttributeFinderSpecification>();
        val evictedOnly = new ArrayList<AttributeFinderSpecification>();
        val addedOnly   = new ArrayList<>(newSpecs);
        for (val oldSpec : oldSpecs) {
            val match = findShapeMatch(oldSpec, newSpecs);
            if (match != null) {
                swapped.put(oldSpec, match);
                addedOnly.remove(match);
            } else {
                evictedOnly.add(oldSpec);
            }
        }
        return new SwapPlan(swapped, evictedOnly, addedOnly);
    }

    private record SwapPlan(
            Map<AttributeFinderSpecification, AttributeFinderSpecification> swapped,
            List<AttributeFinderSpecification> evictedOnly,
            List<AttributeFinderSpecification> addedOnly) {}

    /**
     * Lists the currently loaded PIP handles.
     *
     * @return an unmodifiable attribute binding of currently loaded handles
     */
    public Set<PipHandle> catalog() {
        lock.lock();

        try {
            return Set.copyOf(handleSpecs.keySet());
        } finally {

            lock.unlock();

        }
    }

    /**
     * Returns documentation for the currently loaded PIPs.
     *
     * @return the {@link LibraryDocumentation} for every PIP currently in the
     * catalog, suitable for IDE
     * hover/completion and offline documentation generation. Returned in load
     * order. Reflects the catalog at
     * the moment of the call.
     */
    public List<LibraryDocumentation> documentation() {
        lock.lock();

        try {
            val docs = new ArrayList<LibraryDocumentation>(handleSpecs.size());
            for (val handle : handleSpecs.keySet()) {
                docs.add(handle.documentation());
            }
            return List.copyOf(docs);
        } finally {

            lock.unlock();

        }
    }

    /**
     * Resolves an invocation to its serving spec. By the catalog's collision rule,
     * at most one spec matches. Visible
     * mainly for tests. Consumers normally exercise resolution implicitly via
     * {@link #open}.
     *
     * @param invocation
     * the policy-driven invocation
     *
     * @return the matching spec, or {@link Optional#empty()} if no loaded PIP
     * serves this invocation
     */
    public Optional<AttributeFinderSpecification> resolve(@NonNull AttributeFinderInvocation invocation) {
        lock.lock();

        try {
            AttributeFinderSpecification exact   = null;
            AttributeFinderSpecification varargs = null;
            for (val specs : handleSpecs.values()) {
                for (val spec : specs) {
                    val match = spec.matches(invocation);
                    if (match == Match.EXACT_MATCH) {
                        if (exact != null) {
                            log.error(ERROR_CATALOG_INVARIANT, invocation.attributeName().full());
                            return Optional.empty();
                        }
                        exact = spec;
                    } else if (match == Match.VARARGS_MATCH && varargs == null) {
                        varargs = spec;
                    }
                }
            }
            if (exact != null) {
                return Optional.of(exact);
            }
            return Optional.ofNullable(varargs);
        } finally {

            lock.unlock();

        }
    }

    @Override
    public AttributeDependenciesSubscription open(@NonNull String subscriptionId,
            @NonNull Set<AttributeFinderInvocation> initialAttributeDependencies,
            @NonNull AttributeBindingsListener listener) {
        if (subscriptionId.isBlank()) {
            throw new IllegalArgumentException(ERROR_SUBSCRIPTION_ID_BLANK);
        }
        val initialDependencies = new LinkedHashSet<>(initialAttributeDependencies);
        if (initialDependencies.isEmpty()) {
            throw new IllegalArgumentException(ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY);
        }

        val subscription = new Subscriber(subscriptionId, initialDependencies, listener);
        try {
            subscription.reconcile(initialDependencies, true);
            for (val invocation : initialDependencies) {
                subscription.awaitConnection(invocation);
            }
            lock.lock();
            try {
                subscription.connected = true;
            } finally {
                lock.unlock();
            }
        } catch (RuntimeException failure) {
            subscription.close();
            throw failure;
        }
        subscription.requestNotification();
        return subscription;
    }

    @Override
    public void close() {
        Collection<AttributeSubscription> toClose;
        val                               registrations = new HashMap<String, AttributeRepository.StateRegistration>();
        lock.lock();

        try {
            closed  = true;
            toClose = new ArrayList<>(allAttributeSubscriptions());
            // Close the subscriptions under the broker lock before releasing any sources.
            for (val subscription : List.copyOf(subscribers.values())) {
                subscription.detachUnderLock();
            }
            // A source that is prepared for a change can be registered before it is the source of its attribute
            // subscription.
            repositoryObservations.forEach((pdpId, observation) -> {
                if (observation.registration != null) {
                    registrations.put(pdpId, observation.registration);
                }
                observation.opened.complete(null);
                observation.sources.clear();
            });
            repositoryObservations.clear();
            pendingConnections.values().forEach(pending -> pending.ready.complete(null));
            pendingConnections.clear();
            changingSources.clear();
            subscribers.clear();
            attributeSubscriptionsByInvocation.clear();
            for (val teardownTask : gracePeriods.values()) {
                teardownTask.future.cancel(false);
            }
            gracePeriods.clear();
        } finally {

            lock.unlock();

        }
        registrations.forEach(this::closeRegistration);
        for (val attributeSubscription : toClose) {
            release(attributeSubscription);
        }
        gracePeriodScheduler.shutdownNow();
    }

    private static String readNamespace(Object instance) {
        val annotation = instance.getClass().getAnnotation(PolicyInformationPoint.class);
        if (annotation == null) {
            throw new PipLoadException(ERROR_ANNOTATION_MISSING.formatted(instance.getClass().getName()));
        }
        val declared  = annotation.name();
        var namespace = declared;
        if (declared == null || declared.isBlank()) {
            namespace = instance.getClass().getSimpleName();
        }
        try {
            requireValidLibraryName(namespace);
            requireNoKeyword(namespace);
        } catch (IllegalArgumentException e) {
            throw new PipLoadException(ERROR_LOAD_PROCESSOR_FAILED.formatted(namespace, e.getMessage()), e);
        }
        return namespace;
    }

    private static List<AttributeFinderSpecification> extractSpecs(Object instance, String namespace) {
        val specs = new ArrayList<AttributeFinderSpecification>();
        for (Method method : instance.getClass().getMethods()) {
            if (!method.isAnnotationPresent(Attribute.class)
                    && !method.isAnnotationPresent(EnvironmentAttribute.class)) {
                continue;
            }
            try {
                val spec = AttributeMethodSignatureProcessor.processAttributeMethod(instance, namespace, method);
                if (spec != null) {
                    specs.add(spec);
                    log.trace("Processed attribute '{}' ({} fixed parameter(s){})", spec.fullyQualifiedName(),
                            spec.parameterTypes().size(), spec.hasVariableNumberOfArguments() ? " plus varargs" : "");
                }
            } catch (RuntimeException e) {
                val attrFqn = namespace + '.' + method.getName();
                log.debug("Failed to process attribute method '{}': {}", attrFqn, e.getMessage());
                throw new PipLoadException(ERROR_LOAD_PROCESSOR_FAILED.formatted(attrFqn, e.getMessage()), e);
            }
        }
        return specs;
    }

    /**
     * Caller holds the broker lock.
     */
    private void checkCollisions(String namespace, List<AttributeFinderSpecification> newSpecs,
            List<AttributeFinderSpecification> excludeFromCheck) {
        for (val candidate : newSpecs) {
            for (val entry : handleSpecs.entrySet()) {
                val existingSpecs = entry.getValue();
                if (existingSpecs == excludeFromCheck) {
                    continue;
                }
                for (val existing : existingSpecs) {
                    if (candidate.collidesWith(existing)) {
                        throw new PipLoadException(ERROR_SPEC_COLLISION.formatted(namespace, candidate.attributeName(),
                                shapeOf(candidate), entry.getKey().pipName()));
                    }
                }
            }
        }
    }

    private static AttributeFinderSpecification findShapeMatch(AttributeFinderSpecification needle,
            List<AttributeFinderSpecification> candidates) {
        for (val candidate : candidates) {
            if (sameShape(needle, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean sameShape(AttributeFinderSpecification a, AttributeFinderSpecification b) {
        return a.fullyQualifiedName().equals(b.fullyQualifiedName())
                && a.isEnvironmentAttribute() == b.isEnvironmentAttribute()
                && a.parameterTypes().size() == b.parameterTypes().size()
                && a.hasVariableNumberOfArguments() == b.hasVariableNumberOfArguments();
    }

    private static String shapeOf(AttributeFinderSpecification spec) {
        val arity = spec.parameterTypes().size();
        return spec.hasVariableNumberOfArguments() ? arity + "+ varargs" : String.valueOf(arity);
    }

    /**
     * Caller holds the broker lock.
     * <p>
     * {@code fresh=true}: always creates a new attribute subscription and appends it to
     * the per-invocation list.
     * {@code fresh=false}: attaches to the first live entry in that list,
     * cancelling its grace period (warm
     * reconnect during the grace period).
     * <p>
     * The list is keyed by the normalized invocation, which drops the {@code fresh}
     * flag. Fresh and non-fresh subscriptions for an otherwise-identical
     * invocation land in the same list. Fresh requests bypass reuse for their
     * own attachment. Later non-fresh requests may reuse any live entry,
     * including one created for a still-attached fresh subscriber.
     */
    private AttributeSubscription attributeSubscriptionFor(AttributeFinderInvocation invocation,
            @Nullable Instant observedAt) {
        // Invocations share under their invocation, which leaves out whether they ask for a fresh one.
        val invocationKey          = invocationKey(invocation);
        val attributeSubscriptions = attributeSubscriptionsByInvocation.computeIfAbsent(invocationKey,
                absent -> new ArrayList<>());
        if (!invocation.options().fresh()) {
            // Attempt to reuse an existing attribute subscription.
            for (val candidate : attributeSubscriptions) {
                // Defensive. Every tear-down path removes from this list under the broker
                // lock before calling close(), so a candidate found here should never be
                // closed. Inexpensive safety net for that invariant.
                if (!candidate.isClosed()) {
                    cancelGracePeriod(candidate);
                    return candidate;
                }
            }
        }
        // No reusable entry or a fresh stream was explicitly requested. Create one.
        val              spec                  = resolve(invocationKey).orElse(null);
        val              attributeSubscription = newAttributeSubscription(invocationKey, spec);
        RepositorySource repository            = null;
        if (spec == null && attributeRepository != null) {
            repository = new RepositorySource(attributeSubscription, this);
            attributeSubscription.changeSource(repository, Optional.empty());
        }
        attributeSubscriptions.add(attributeSubscription);
        if (!(repository != null && observedAt != null && bindFromRepositoryState(repository, observedAt))) {
            pendingConnections.put(attributeSubscription, new PendingConnection());
        }
        return attributeSubscription;
    }

    /** An attribute subscription whose source is not connected yet has no attribute binding to capture. */
    private Optional<AttributeBinding> attributeBindingIfConnected(AttributeSubscription attributeSubscription) {
        return pendingConnections.containsKey(attributeSubscription) ? Optional.empty()
                : attributeSubscription.attributeBinding();
    }

    /**
     * Returns the invocation with its {@code fresh} flag zeroed. Used as the
     * dedup-map key so subscribers with different
     * {@code fresh} values for the same underlying attribute share a per-invocation
     * list.
     */
    private static AttributeFinderInvocation invocationKey(AttributeFinderInvocation invocation) {
        val options = invocation.options();
        if (!options.fresh()) {
            return invocation;
        }
        return new AttributeFinderInvocation(invocation.pdpId(), invocation.attributeName(), invocation.entity(),
                invocation.arguments(), new AttributeOptions(options.initialTimeOut(), options.pollInterval(),
                        options.backoff(), options.gracePeriod(), options.retries(), false),
                invocation.ctx());
    }

    private Instant observationTime() {
        return Objects.requireNonNull(AttributeSourceCall.invoke(timestampSource::instant));
    }

    private AttributeSubscription newAttributeSubscription(AttributeFinderInvocation invocation,
            @Nullable AttributeFinderSpecification spec) {
        val holder = new AttributeSubscription[1];
        holder[0] = new AttributeSubscription(invocation, null, spec, this::observationTime,
                value -> requestNotifications(holder[0]), lock);
        return holder[0];
    }

    private static void release(AttributeSubscription attributeSubscription) {
        AttributeSourceCall.invoke(() -> {
            attributeSubscription.close();
            return null;
        });
    }

    private static void release(Source source) {
        AttributeSourceCall.invoke(() -> {
            source.close();
            return null;
        });
    }

    /**
     * Waits until {@code attachment} is finished. A thread may wait for an
     * attachment that another thread finishes, also from inside an attribute
     * source. It must not wait if the owner of the attachment waits, directly or
     * through other threads, for this thread: that is a cycle of attribute
     * dependencies, which would never finish. Checking the chain and entering
     * this thread into it happen under the broker lock, so of two threads that
     * close a cycle at the same time, the second one detects it.
     */
    private void awaitAttachment(Attachment attachment, CompletableFuture<@Nullable RuntimeException> finished) {
        val     current = Thread.currentThread();
        boolean waiting = false;
        lock.lock();
        try {
            if (!finished.isDone()) {
                val visited = new HashSet<Thread>();
                var owner   = attachment.owner;
                while (owner != null && visited.add(owner)) {
                    if (owner == current) {
                        throw new IllegalStateException(ERROR_CYCLIC_ATTRIBUTE_DEPENDENCY);
                    }
                    val next = waitingFor.get(owner);
                    owner = next == null ? null : next.owner;
                }
                waitingFor.put(current, attachment);
                waiting = true;
            }
        } finally {
            lock.unlock();
        }
        try {
            val failure = finished.join();
            if (failure != null) {
                throw failure;
            }
        } finally {
            if (waiting) {
                lock.lock();
                try {
                    waitingFor.remove(current);
                } finally {
                    lock.unlock();
                }
            }
        }
    }

    /** An open waits for the connection. A notification that adds attribute dependencies only starts it. */
    private void connect(AttributeSubscription attributeSubscription, PendingConnection pending, boolean wait) {
        val     onThisStack = wait && AttributeSourceCall.active();
        @Nullable
        Thread  worker      = null;
        boolean claim;
        lock.lock();
        try {
            if (pendingConnections.get(attributeSubscription) != pending) {
                return;
            }
            claim           = !pending.claimed;
            pending.claimed = true;
            if (claim) {
                // An independent, unclaimed nested source can be prepared on this stack.
                if (onThisStack) {
                    pending.owner = Thread.currentThread();
                } else {
                    worker        = Thread.ofVirtual()
                            .unstarted(() -> finishConnecting(attributeSubscription, pending));
                    pending.owner = worker;
                }
            }
        } finally {
            lock.unlock();
        }
        if (worker != null) {
            worker.start();
        } else if (claim) {
            finishConnecting(attributeSubscription, pending);
        }
        if (wait) {
            awaitAttachment(pending, pending.ready);
        }
    }

    private void finishConnecting(AttributeSubscription attributeSubscription, PendingConnection pending) {
        try {
            connectSource(attributeSubscription, pending);
            lock.lock();
            try {
                if (!changingSources.containsKey(attributeSubscription)
                        && pendingConnections.remove(attributeSubscription, pending)) {
                    pending.ready.complete(null);
                }
            } finally {
                lock.unlock();
            }
            requestNotifications(attributeSubscription);
        } catch (RuntimeException failure) {
            connectionFailed(attributeSubscription, pending, null, failure);
        }
    }

    /**
     * Connects the source an attribute subscription was created for. A change of
     * the source that is under way brings its own source, so nothing is connected
     * here then.
     */
    private void connectSource(AttributeSubscription attributeSubscription, PendingConnection pending) {
        Source source;
        lock.lock();
        try {
            if (!isCurrent(attributeSubscription, pending)) {
                return;
            }
            source = attributeSubscription.source();
        } finally {
            lock.unlock();
        }
        switch (source) {
        case RepositorySource repository -> repository.start();
        case PipSource pip               -> connectPip(attributeSubscription, pending, pip);
        case NoSource none               -> bindUndefined(attributeSubscription, pending);
        }
    }

    /** Caller holds the broker lock. */
    private boolean isCurrent(AttributeSubscription attributeSubscription, PendingConnection pending) {
        return pendingConnections.get(attributeSubscription) == pending
                && !changingSources.containsKey(attributeSubscription) && !closed;
    }

    /** Neither a PIP nor the attribute repository serves the invocation. */
    private void bindUndefined(AttributeSubscription attributeSubscription, PendingConnection pending) {
        val observedAt = observationTimeOrEpoch();
        lock.lock();
        try {
            if (isCurrent(attributeSubscription, pending)) {
                attributeSubscription.changeSource(NoSource.INSTANCE,
                        Optional.of(new AttributeBinding(Value.UNDEFINED, observedAt)));
            }
        } finally {
            lock.unlock();
        }
    }

    private void connectPip(AttributeSubscription attributeSubscription, PendingConnection pending, PipSource pip) {
        val     prepared = wrappedAttributeFinder(pip.specification(), attributeSubscription.invocation(), false);
        boolean accepted;
        lock.lock();
        try {
            accepted = isCurrent(attributeSubscription, pending) && pip.connect(prepared);
        } finally {
            lock.unlock();
        }
        if (accepted) {
            pip.start();
        } else {
            prepared.close();
        }
    }

    /**
     * Wraps the attribute finder of {@code spec} for {@code invocation}. A source
     * that is to take the place of another source knows only when it takes that
     * place whether there is an attribute binding to keep. Until then its wrapper
     * withholds the first value placeholder.
     */
    private static ResilientWrappedAttributeFinder wrappedAttributeFinder(AttributeFinderSpecification spec,
            AttributeFinderInvocation invocation, boolean awaitingFirstValue) {
        return AttributeSourceCall.invoke(() -> new ResilientWrappedAttributeFinder(invocation,
                openSyncFirstThenLazy(rawAttributeFinder(spec, invocation)), awaitingFirstValue));
    }

    /**
     * Makes the first call of {@code supplier} happen at once, on the current
     * thread, and hands its stream to the wrapper when the wrapper polls for the
     * first time. Every later poll calls {@code supplier} directly. Calling the
     * attribute finder synchronously lets a PIP register listeners, open
     * connections and do its other setup before this method returns, so that values
     * the PIP emits right away are not lost.
     * <p>
     * If the synchronous call throws, for example because a connection cannot be
     * opened at the moment, nothing is kept. The wrapper is still built, and its
     * first poll calls {@code supplier} again. The exception then counts as a
     * failed attempt and is retried with backoff. Without this, an open, load or
     * swap would fail on the thread of the caller instead of recovering.
     * <p>
     * The result is {@link AutoCloseable}, so that the wrapper can release a stream
     * that was opened synchronously and never read, when the wrapper is closed
     * first. Without this, sources that are connected and closed in quick
     * succession would leak streams of the PIP that nobody reads.
     */
    private static Supplier<Stream<Value>> openSyncFirstThenLazy(Supplier<Stream<Value>> supplier) {
        return new SyncFirstThenLazySupplier(supplier);
    }

    private static final class SyncFirstThenLazySupplier implements Supplier<Stream<Value>>, AutoCloseable {

        private final Supplier<Stream<Value>>        delegate;
        private final AtomicReference<Stream<Value>> first;

        SyncFirstThenLazySupplier(Supplier<Stream<Value>> delegate) {
            this.delegate = delegate;
            Stream<Value> opened;
            try {
                opened = delegate.get();
            } catch (RuntimeException | Error e) {
                // An Error of a PIP, such as a missing class, is retried by the wrapper and reaches the subscribers as
                // an error value.
                log.debug("The synchronous first call of the attribute finder threw. The wrapper retries: {}",
                        e.getMessage());
                opened = null;
            }
            this.first = new AtomicReference<>(opened);
        }

        @Override
        public Stream<Value> get() {
            val preopenedStream = first.getAndSet(null);
            return preopenedStream != null ? preopenedStream : delegate.get();
        }

        @Override
        public void close() {
            val unclaimed = first.getAndSet(null);
            if (unclaimed != null) {
                try {
                    AttributeSourceCall.close(unclaimed);
                } catch (RuntimeException ignored) {
                    // best-effort cleanup of an abandoned synchronous open
                }
            }
        }
    }

    private static final class RepositoryObservation extends Attachment {
        final Set<RepositorySource>                         sources = new HashSet<>();
        final CompletableFuture<@Nullable RuntimeException> opened  = new CompletableFuture<>();
        AttributeRepository.@Nullable StateRegistration     registration;
        @Nullable
        RepositoryState                                     latest;
        @Nullable
        Instant                                             observedAt;
    }

    /** An additional source joins the latest accepted complete state under the capture lock. */
    private boolean bindFromRepositoryState(RepositorySource source, Instant observedAt) {
        val observation = repositoryObservations.get(source.invocation().pdpId());
        if (observation == null || observation.registration == null) {
            return false;
        }
        observation.sources.add(source);
        source.install(observation.latest, observedAt);
        return true;
    }

    void startRepositoryInvocation(RepositorySource source) {
        val                   pdpId = source.invocation().pdpId();
        RepositoryObservation observation;
        boolean               acquire;
        lock.lock();
        try {
            if (closed || source.isClosed() || attributeRepository == null) {
                return;
            }
            observation = repositoryObservations.get(pdpId);
            acquire     = observation == null;
            if (acquire) {
                observation       = new RepositoryObservation();
                observation.owner = Thread.currentThread();
                repositoryObservations.put(pdpId, observation);
            }
            observation.sources.add(source);

        } finally {
            lock.unlock();
        }
        if (acquire) {
            acquireRepository(pdpId, observation);
        }
        awaitAttachment(observation, observation.opened);
        if (!acquire) {
            val observedAt = observationTimeOrEpoch();
            lock.lock();
            try {
                if (!source.isClosed() && repositoryObservations.get(pdpId) == observation
                        && observation.registration != null) {
                    source.install(observation.latest, observedAt);
                }
            } finally {
                lock.unlock();
            }
        }
        requestNotifications(source.owner());
    }

    private void acquireRepository(String pdpId, RepositoryObservation observation) {
        AttributeRepository.StateRegistration candidate = null;
        try {
            val listener = new AttributeRepository.StateListener(
                    state -> applyRepositoryState(pdpId, observation, state, Subscriber::requestNotification),
                    state -> applyRepositoryState(pdpId, observation, state, Subscriber::requestNotificationAsync));
            candidate = AttributeSourceCall.invoke(() -> attributeRepository.observeState(pdpId, listener));
            val lease   = candidate;
            val initial = AttributeSourceCall.invoke(lease::initialState);
            listener.accept(initial);
            Set<Subscriber> affected = Set.of();
            lock.lock();
            try {
                if (!closed && repositoryObservations.get(pdpId) == observation) {
                    observation.registration = candidate;
                    candidate                = null;
                    affected                 = rebindFromRepositoryState(observation);
                    observation.opened.complete(null);
                }
            } finally {
                lock.unlock();
            }
            affected.forEach(Subscriber::requestNotification);
        } catch (RuntimeException failure) {
            failRepository(pdpId, observation, failure);
        } catch (Error failure) {
            // Without this, readers waiting for the registration would wait forever.
            failRepository(pdpId, observation,
                    new IllegalStateException(ERROR_REPOSITORY_FAILED.formatted(failure), failure));
        } finally {
            if (candidate != null) {
                closeRegistration(pdpId, candidate);
            }
        }
    }

    private boolean newer(String pdpId, RepositoryObservation observation, RepositoryState state) {
        return !closed && repositoryObservations.get(pdpId) == observation
                && (observation.latest == null || state.revision() > observation.latest.revision());
    }

    private void applyRepositoryState(String pdpId, RepositoryObservation observation, RepositoryState next,
            Consumer<Subscriber> notifySubscriber) {
        lock.lock();
        try {
            if (!newer(pdpId, observation, next)) {
                return;
            }
        } finally {
            lock.unlock();
        }
        // A view that cannot be timestamped is still the current state of the repository.
        val             observedAt = observationTimeOrEpoch();
        Set<Subscriber> affected;
        lock.lock();
        try {
            if (!newer(pdpId, observation, next)) {
                return;
            }
            observation.observedAt = observedAt;
            observation.latest     = next;
            affected               = observation.registration == null ? Set.of()
                    : rebindFromRepositoryState(observation);
        } finally {
            lock.unlock();
        }
        affected.forEach(notifySubscriber);
    }

    private static Set<Subscriber> rebindFromRepositoryState(RepositoryObservation observation) {
        val affected = new HashSet<Subscriber>();
        for (val source : observation.sources) {
            if (source.install(observation.latest, observation.observedAt)) {
                affected.addAll(source.owner().subscribers());
            }
        }
        affected.removeIf(subscription -> !subscription.needsNotification());
        return affected;
    }

    /**
     * A repository that cannot be observed for a PDP id is not a reason to end a
     * subscription. Every attribute subscription it serves for that PDP id holds an error value. A
     * repository reports an outage as an unavailable view, so this is reached only
     * by a repository that throws against its contract.
     */
    private void failRepository(String pdpId, RepositoryObservation observation, RuntimeException failure) {
        val                                   observedAt = observationTimeOrEpoch();
        val                                   failed     = new ArrayList<FailedSource>();
        AttributeRepository.StateRegistration registration;
        lock.lock();
        try {
            if (closed || repositoryObservations.get(pdpId) != observation) {
                return;
            }
            repositoryObservations.remove(pdpId);
            registration = observation.registration;
            observation.opened.complete(failure);
            for (val source : observation.sources) {
                // A source that is still being prepared to take the place of another
                // source is refused when it tries to, and fails the change of the source.
                source.registrationFailed(failure);
                val attributeSubscription = source.owner();
                if (attributeSubscription.source() == source && isResident(attributeSubscription)) {
                    failed.add(failInPlace(attributeSubscription, failure, observedAt, true));
                }
            }
            observation.sources.clear();
            observation.registration = null;
        } finally {
            lock.unlock();
        }
        failed.forEach(failedSource -> afterFailure(failedSource, failure));
        if (registration != null) {
            closeRegistration(pdpId, registration);
        }
    }

    private void closeRegistration(String pdpId, AttributeRepository.StateRegistration registration) {
        try {
            AttributeSourceCall.invoke(() -> {
                registration.close();
                return null;
            });
        } catch (RuntimeException failure) {
            log.error(ERROR_REPOSITORY_CLOSE, pdpId, failure);
        }
    }

    /**
     * Closes the observation of a PDP id when its last source closes. Its identity
     * is removed under the broker lock before detaching, so an update already in
     * flight cannot revive it. Other sources of the PDP id keep their shared
     * observation.
     */
    void stopRepositoryInvocation(RepositorySource source) {
        AttributeRepository.StateRegistration toClose = null;
        val                                   pdpId   = source.invocation().pdpId();
        lock.lock();
        try {
            val observation = repositoryObservations.get(pdpId);
            if (observation != null && observation.sources.remove(source) && observation.sources.isEmpty()) {
                repositoryObservations.remove(pdpId);
                observation.opened.complete(null);
                toClose = observation.registration;
            }
        } finally {
            lock.unlock();
        }
        if (toClose != null) {
            closeRegistration(pdpId, toClose);
        }
    }

    /**
     * A source that cannot be attached is not a reason to end a subscription. Only
     * while the failed connection or change of the source is still the current
     * one, the attribute subscription is left without a source and holds the
     * failure as an error value.
     */
    private void connectionFailed(AttributeSubscription attributeSubscription, @Nullable PendingConnection expected,
            @Nullable SourceChange selection, RuntimeException failure) {
        val          observedAt = observationTimeOrEpoch();
        FailedSource failed;
        lock.lock();
        try {
            if (!isResident(attributeSubscription)
                    || expected != null && pendingConnections.get(attributeSubscription) != expected
                    || (expected != null || selection != null)
                            && changingSources.get(attributeSubscription) != selection) {
                return;
            }
            // A change of the source that failed itself is not carried over: it would fail again.
            failed = failInPlace(attributeSubscription, failure, observedAt, selection == null);
        } finally {
            lock.unlock();
        }
        afterFailure(failed, failure);
    }

    /** Caller holds the broker lock. */
    private boolean isResident(AttributeSubscription attributeSubscription) {
        val residents = attributeSubscriptionsByInvocation.get(attributeSubscription.invocation());
        return residents != null && residents.contains(attributeSubscription);
    }

    /**
     * The time of an observation serves the audit of a decision only, and the
     * clock is a dependency that must never throw. If it does, that is logged, and
     * the observation is recorded at the epoch, which marks its time as unknown.
     */
    private Instant observationTimeOrEpoch() {
        try {
            return observationTime();
        } catch (RuntimeException unavailable) {
            if (clockFailureLog.isDue()) {
                log.error(ERROR_CLOCK_FAILED, unavailable.getMessage(), unavailable);
            }
            return Instant.EPOCH;
        }
    }

    /**
     * An attribute subscription whose source could not be attached, the source it
     * had, and the change of the source that is to be applied to it next.
     */
    private record FailedSource(
            AttributeSubscription attributeSubscription,
            Source previous,
            @Nullable SourceChange pending) {}

    /**
     * Caller holds the broker lock, and {@code attributeSubscription} is resident.
     * It is left without a source and holds the failure as an error value. Its
     * subscribers stay. A change of the source that was under way is applied anew
     * if {@code carryPendingChange} is set. Otherwise the source is selected anew
     * when a PIP for the attribute is loaded, or for a subscriber that attaches
     * after this attribute subscription was closed.
     */
    private FailedSource failInPlace(AttributeSubscription attributeSubscription, RuntimeException failure,
            Instant observedAt, boolean carryPendingChange) {
        val previous = attributeSubscription.changeSource(NoSource.INSTANCE,
                Optional.of(new AttributeBinding(Value.error(failure), observedAt)));
        completeOpening(attributeSubscription);
        val          underWay = changingSources.remove(attributeSubscription);
        SourceChange pending  = null;
        if (carryPendingChange && underWay != null) {
            pending = new SourceChange(attributeSubscription, underWay.desired());
            changingSources.put(attributeSubscription, pending);
        }
        cancelGracePeriod(attributeSubscription);
        return new FailedSource(attributeSubscription, previous, pending);
    }

    /** Caller holds the broker lock. Whoever waits for the connection of the source stops waiting. */
    private void completeOpening(AttributeSubscription attributeSubscription) {
        val pending = pendingConnections.remove(attributeSubscription);
        if (pending != null) {
            pending.ready.complete(null);
        }
    }

    /**
     * Closes the source that failed, lets the subscribers see the error value and
     * applies the change of the source that was carried over. Called without the
     * broker lock.
     */
    private void afterFailure(FailedSource failed, RuntimeException failure) {
        val attributeSubscription = failed.attributeSubscription();
        release(failed.previous());
        if (connectionFailureLog.isDue()) {
            log.error(ERROR_SOURCE_NOT_ATTACHED, attributeSubscription.invocation().attributeName().full(),
                    failure.getMessage(), failure);
        }
        requestNotifications(attributeSubscription);
        val pending = failed.pending();
        if (pending == null) {
            reclaimIfOrphaned(attributeSubscription);
        } else {
            Thread.startVirtualThread(() -> {
                applyChange(pending);
                reclaimIfOrphaned(attributeSubscription);
            });
        }
    }

    /**
     * Makes the prepared source the source of the attribute subscription, if the
     * change is still the current one. A prepared repository source must still
     * belong to a live registration at this point. The attribute subscription keeps
     * its place and its subscribers.
     * <p>
     * A change of the source never takes the value of an attribute away. Whatever
     * the previous source delivered, a value of a PIP or of the repository, the
     * absence of a source or a failure, stays until a new PIP delivers. The
     * attribute repository and the absence of every source bind at once.
     *
     * @return the previous source, which the caller closes, or {@code null} if the
     * change was refused
     */
    private @Nullable Source changeSource(SourceChange change, Source next, @Nullable Instant observedAt) {
        val attributeSubscription = change.attributeSubscription();
        lock.lock();
        try {
            if (closed || changingSources.get(attributeSubscription) != change || !isResident(attributeSubscription)) {
                return null;
            }
            val binding  = switch (next) {
                         case PipSource pip               -> attributeBindingIfConnected(attributeSubscription);
                         case RepositorySource repository -> {
                             repository.throwIfRegistrationFailed();
                             yield repository.attributeBinding();
                         }
                         case NoSource none               ->
                             Optional.of(new AttributeBinding(Value.UNDEFINED, observedAt));
                         };
            val previous = attributeSubscription.changeSource(next, binding);
            if (binding.isEmpty() && next instanceof PipSource pip) {
                pip.stopAwaitingFirstValue();
            }
            changingSources.remove(attributeSubscription);
            completeOpening(attributeSubscription);
            cancelGracePeriod(attributeSubscription);
            return previous;
        } finally {
            lock.unlock();
        }
    }

    /** A change of the source during a grace period leaves an attribute subscription with no subscriber. */
    private void reclaimIfOrphaned(AttributeSubscription attributeSubscription) {
        boolean releaseNow;
        lock.lock();
        try {
            releaseNow = closeIfUnused(attributeSubscription);
        } finally {
            lock.unlock();
        }
        if (releaseNow) {
            release(attributeSubscription);
        }
    }

    /** Drops zero-grace ownership in the same transition as the last detach. */
    private boolean closeIfUnused(AttributeSubscription attributeSubscription) {
        val residents = attributeSubscriptionsByInvocation.get(attributeSubscription.invocation());
        if (attributeSubscription.refcount() > 0 || residents == null || !residents.contains(attributeSubscription)) {
            return false;
        }
        if (!closed && residents.size() == 1
                && attributeSubscription.invocation().options().gracePeriod().isPositive()) {
            if (!gracePeriods.containsKey(attributeSubscription)) {
                startGracePeriod(attributeSubscription);
            }
            return false;
        }
        cancelGracePeriod(attributeSubscription);
        removeFromList(attributeSubscription);
        return true;
    }

    /**
     * Returns the raw attribute finder: the call of the attribute finder of {@code
     * spec} for {@code invocation}, which the {@link
     * ResilientWrappedAttributeFinder} makes at the start of each attempt. A {@link
     * RuntimeException} of the call is passed on, so that the wrapper treats a
     * failure to open the stream like a failure in the middle of it: a failed
     * attempt, a backoff with jitter and, when the retries are used up, an error
     * value. A transient failure to connect, such as an MQTT broker that is briefly
     * down or an HTTP 503, recovers on the same schedule as a transient failure of
     * a stream.
     */
    private static Supplier<Stream<Value>> rawAttributeFinder(AttributeFinderSpecification spec,
            AttributeFinderInvocation invocation) {
        return () -> AttributeSourceCall.invoke(() -> spec.attributeFinder().invoke(invocation));
    }

    /**
     * Returns an attribute binding of every live attribute subscription across all per-invocation
     * lists. Caller holds the broker lock.
     */
    private List<AttributeSubscription> allAttributeSubscriptions() {
        val all = new ArrayList<AttributeSubscription>();
        for (val attributeSubscriptions : attributeSubscriptionsByInvocation.values()) {
            all.addAll(attributeSubscriptions);
        }
        return all;
    }

    /**
     * Caller holds the broker lock. Removes the attribute subscription from its
     * invocation's list, dropping the list itself
     * when it becomes empty.
     */
    private void removeFromList(AttributeSubscription attributeSubscription) {
        completeOpening(attributeSubscription);
        changingSources.remove(attributeSubscription);
        val attributeSubscriptions = attributeSubscriptionsByInvocation.get(attributeSubscription.invocation());
        if (attributeSubscriptions == null) {
            return;
        }
        attributeSubscriptions.remove(attributeSubscription);
        if (attributeSubscriptions.isEmpty()) {
            attributeSubscriptionsByInvocation.remove(attributeSubscription.invocation());
        }
    }

    /**
     * Caller holds the broker lock. Cancels the grace period of
     * {@code attributeSubscription}, if one is running.
     */
    private void cancelGracePeriod(AttributeSubscription attributeSubscription) {
        val gracePeriod = gracePeriods.remove(attributeSubscription);
        if (gracePeriod != null) {
            gracePeriod.future.cancel(false);
        }
    }

    /**
     * Caller holds the broker lock. Starts the grace period of the attribute
     * subscription, as long as its invocation asks for. The attribute subscription is
     * closed when it ends.
     * The task is idempotent against cancellation via {@link #gracePeriods}.
     */
    private void startGracePeriod(AttributeSubscription attributeSubscription) {
        if (closed) {
            // close() already tears down everything and shut down the scheduler.
            return;
        }
        val interval = new GracePeriod();
        interval.future = gracePeriodScheduler.schedule(() -> gracePeriodElapsed(attributeSubscription, interval),
                attributeSubscription.invocation().options().gracePeriod().toMillis(), TimeUnit.MILLISECONDS);
        gracePeriods.put(attributeSubscription, interval);
    }

    private static final class GracePeriod {
        private ScheduledFuture<?> future;
    }

    private void gracePeriodElapsed(AttributeSubscription attributeSubscription, GracePeriod interval) {
        lock.lock();

        try {
            if (!gracePeriods.remove(attributeSubscription, interval)) {
                return;
            }
            if (attributeSubscription.refcount() > 0) {
                return;
            }
            removeFromList(attributeSubscription);
        } finally {

            lock.unlock();

        }
        release(attributeSubscription);
    }

    /**
     * Called when an attribute subscription has a new attribute binding. Requests a
     * notification for each of its subscribers that needs one. Only the subscribers
     * of this attribute subscription are looked at, not all subscribers of the
     * broker.
     */
    private void requestNotifications(AttributeSubscription attributeSubscription) {
        List<Subscriber> toNotify;
        lock.lock();

        try {
            toNotify = new ArrayList<>();
            for (val subscriber : attributeSubscription.subscribers()) {
                if (subscriber.needsNotification()) {
                    toNotify.add(subscriber);
                }
            }
        } finally {

            lock.unlock();

        }
        toNotify.forEach(Subscriber::requestNotification);
    }

    void unloadHandle(PipHandleImpl handle) {
        List<AttributeFinderSpecification> evicted;
        List<SourceChange>                 changes;
        lock.lock();

        try {
            evicted = handleSpecs.remove(handle);
            if (evicted == null) {
                return;
            }
            handle.loaded.set(false);

            changes = selectChanges(Map.of(), evicted);
        } finally {

            lock.unlock();

        }
        changes.forEach(this::applyChange);
        log.debug("Unloaded PIP '{}' ({} attribute(s) removed)", handle.pipName(), evicted.size());
    }

    /**
     * One subscriber of the broker. Holds its attribute dependencies, the attribute
     * subscription for each of them, the attribute bindings that were already
     * delivered, and the listener. Serializes its notifications through a {@link
     * CoalescingRunner}: values that arrive during a notification that is under way
     * collapse into one further notification afterwards, with the latest attribute
     * bindings.
     */
    final class Subscriber implements AttributeDependenciesSubscription {

        final String                                          id;
        final CoalescingRunner                                coalescer;
        final AttributeBindingsListener                       listener;
        Set<AttributeFinderInvocation>                        attributeDependencies;
        Map<AttributeFinderInvocation, AttributeSubscription> attributeSubscriptions = new HashMap<>();
        boolean                                               subscriptionClosed     = false;

        private boolean opening = true;
        private boolean connected;

        private void awaitConnection(AttributeFinderInvocation invocation) {
            while (true) {
                AttributeSubscription attributeSubscription;
                PendingConnection     pending;
                lock.lock();
                try {
                    attributeSubscription = attributeSubscriptions.get(invocation);
                    pending               = pendingConnections.get(attributeSubscription);
                } finally {
                    lock.unlock();
                }
                if (pending == null) {
                    return;
                }
                connect(attributeSubscription, pending, true);
            }
        }

        private final Map<AttributeFinderInvocation, AttributeBinding> deliveredBindings = new HashMap<>();

        // Rate-limits the should-never-happen the listener contract-violation error logs to
        // one per minute.
        private long    lastErrorLogNanos;
        private boolean errorLogged;

        Subscriber(String id,
                Set<AttributeFinderInvocation> attributeDependencies,
                AttributeBindingsListener listener) {
            this.id                    = id;
            this.attributeDependencies = attributeDependencies;
            this.listener              = listener;
            this.coalescer             = new CoalescingRunner(this::notifySubscriber);
        }

        @Override
        public void close() {
            List<AttributeSubscription> refcountZeroed;
            lock.lock();

            try {
                if (subscriptionClosed) {
                    return;
                }
                refcountZeroed = detachUnderLock();
            } finally {

                lock.unlock();

            }
            for (val attributeSubscription : refcountZeroed) {
                release(attributeSubscription);
            }
            log.trace("Closed subscription '{}'", id);
        }

        private List<AttributeSubscription> detachUnderLock() {
            subscriptionClosed = true;
            subscribers.remove(id, this);
            val zeroed = new ArrayList<AttributeSubscription>();
            for (val attributeSubscription : attributeSubscriptions.values()) {
                if (attributeSubscription.detach(this) <= 0 && closeIfUnused(attributeSubscription)) {
                    zeroed.add(attributeSubscription);
                }
            }
            attributeSubscriptions.clear();
            deliveredBindings.clear();
            attributeDependencies = Set.of();
            return zeroed;
        }

        /**
         * Caller holds the broker lock. First attribute bindings wait until all
         * attribute dependencies are bound. A new attribute binding of an attribute
         * dependency that was already delivered needs a notification even while others
         * are unbound. The identity of an attribute binding tells a new value from one
         * that a notification has already captured, also when value and time are equal.
         */
        boolean needsNotification() {
            if (subscriptionClosed || opening) {
                return false;
            }
            boolean allFulfilled  = true;
            boolean hasFirstValue = false;
            for (val invocation : attributeDependencies) {
                val attributeSubscription = attributeSubscriptions.get(invocation);
                val current               = attributeSubscription == null ? null
                        : attributeBindingIfConnected(attributeSubscription).orElse(null);
                if (current == null) {
                    allFulfilled = false;
                    continue;
                }
                val previous = deliveredBindings.get(invocation);
                if (previous == null) {
                    hasFirstValue = true;
                } else if (previous != current) {
                    return true;
                }
            }
            return allFulfilled && hasFirstValue;
        }

        /**
         * Captures the attribute bindings of this subscriber's attribute dependencies.
         * The caller holds the broker lock. The attribute bindings of the repository
         * change together under that lock, and a PIP value is accepted under it, so the
         * immutable result is consistent and stays fixed after the lock is released. It
         * holds only this subscriber's attribute dependencies, not the whole state of
         * the repository. Each attribute subscription is read once, so attribute
         * dependencies that share it get the same attribute binding.
         */
        Map<AttributeFinderInvocation, AttributeBinding> captureBindings() {
            val bindingsByInvocation = HashMap
                    .<AttributeFinderInvocation, AttributeBinding>newHashMap(attributeDependencies.size());
            val observations         = new IdentityHashMap<AttributeSubscription, Optional<AttributeBinding>>(
                    attributeDependencies.size());
            for (val invocation : attributeDependencies) {
                val attributeSubscription = attributeSubscriptions.get(invocation);
                if (attributeSubscription == null) {
                    continue;
                }
                observations
                        .computeIfAbsent(attributeSubscription,
                                PolicyInformationPointAttributeBroker.this::attributeBindingIfConnected)
                        .ifPresent(binding -> bindingsByInvocation.put(invocation, binding));
            }
            return Map.copyOf(bindingsByInvocation);
        }

        void requestNotification() {
            if (!AttributeSourceCall.active()) {
                coalescer.requestRun();
            } else {
                requestNotificationAsync();
            }
        }

        private void requestNotificationAsync() {
            coalescer.requestRunAsync();
        }

        /**
         * Runs one notification. Under the broker lock it checks again whether the
         * subscriber is closed and whether a notification is needed, captures the
         * attribute bindings and remembers them as delivered. So an update that arrives
         * while the listener runs is recognized even when the listener adds attribute
         * dependencies. The listener runs outside the lock and keeps its captured
         * attribute bindings when newer values arrive meanwhile. Its returned attribute
         * dependencies are applied afterwards.
         */
        private void notifySubscriber() {
            Map<AttributeFinderInvocation, AttributeBinding> bindingsByInvocation;
            lock.lock();
            try {
                if (subscriptionClosed || opening && !connected) {
                    return;
                }
                opening = false;
                if (!needsNotification()) {
                    return;
                }
                bindingsByInvocation = captureBindings();
                deliveredBindings.putAll(bindingsByInvocation);
            } finally {
                lock.unlock();
            }
            Set<AttributeFinderInvocation> nextAttributeDependencies;
            try {
                nextAttributeDependencies = listener.onAttributeBindings(bindingsByInvocation);
            } catch (RuntimeException e) {
                // Engine invariant: the listener must never throw. As a last resort this is
                // logged and survived. Nothing is thrown onto this thread, which sources share.
                logRateLimited(() -> log.error(ERROR_LISTENER_THREW, id, e.getMessage(), e));
                return;
            }
            if (nextAttributeDependencies == null || nextAttributeDependencies.isEmpty()) {
                // Engine invariant: the listener must return attribute dependencies. As a last
                // resort this is logged, the current attribute dependencies are kept, and
                // nothing is thrown onto this thread.
                logRateLimited(() -> log.error(ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_INVALID, id));
                return;
            }
            try {
                applyAttributeDependencies(Set.copyOf(nextAttributeDependencies));
            } catch (RuntimeException e) {
                // Engine invariant: applying attribute dependencies must never throw. As a last
                // resort this is logged and survived with the attribute dependencies in place.
                logRateLimited(() -> log.error(ERROR_ATTRIBUTE_DEPENDENCIES_NOT_APPLIED, id, e.getMessage(), e));
            }
        }

        private void logRateLimited(Runnable logCall) {
            val now = System.nanoTime();
            if (!errorLogged || now - lastErrorLogNanos >= LOG_INTERVAL_NANOS) {
                logCall.run();
                lastErrorLogNanos = now;
                errorLogged       = true;
            }
        }

        /**
         * Applies the complete set of attribute dependencies the listener returned, not
         * a delta. New attribute dependencies attach to the attribute subscription of
         * their invocation. Afterwards it is checked again whether a notification is
         * needed: all new attribute dependencies may already be bound, or a kept one
         * may have a new attribute binding. Removed attribute dependencies release the
         * references of this subscriber and do not by themselves request a
         * notification.
         */
        private void applyAttributeDependencies(Set<AttributeFinderInvocation> nextAttributeDependencies) {
            val changes = reconcile(nextAttributeDependencies, false);
            if (changes == null) {
                return;
            }
            for (val attributeSubscription : changes.toClose()) {
                Thread.startVirtualThread(() -> release(attributeSubscription));
            }
            changes.pendingConnections()
                    .forEach((attributeSubscription, pending) -> connect(attributeSubscription, pending, false));
            if (changes.needsNotification()) {
                requestNotification();
            }
        }

        /**
         * The initial attribute dependencies and a set a listener returned are applied
         * the same way, in one step under the broker lock. An attribute subscription
         * that is new at an observed repository is bound at once and needs a timestamp
         * for that. The clock is read outside the lock. After the lock is taken again,
         * the handle, the selection of the source and the need for the timestamp are
         * checked anew.
         */
        private @Nullable DependencyChanges reconcile(Set<AttributeFinderInvocation> next, boolean initial) {
            Instant observedAt = null;
            while (true) {
                lock.lock();
                try {
                    if (initial) {
                        validateNewHandle();
                    } else if (closed || subscriptionClosed || next.equals(attributeDependencies)) {
                        return null;
                    }
                    if (observedAt != null || !needsBindingTime(next)) {
                        if (initial) {
                            subscribers.put(id, this);
                        }
                        return installAttributeDependencies(next, observedAt);
                    }
                } finally {
                    lock.unlock();
                }
                observedAt = observationTimeOrEpoch();
            }
        }

        private boolean needsBindingTime(Set<AttributeFinderInvocation> invocations) {
            if (closed || subscriptionClosed || repositoryObservations.isEmpty()) {
                return false;
            }
            for (val invocation : invocations) {
                if (attributeSubscriptions.containsKey(invocation)) {
                    continue;
                }
                val invocationKey = invocationKey(invocation);
                val observation   = repositoryObservations.get(invocationKey.pdpId());
                if (observation != null && observation.registration != null
                        && (invocation.options().fresh()
                                || !attributeSubscriptionsByInvocation.containsKey(invocationKey))
                        && resolve(invocationKey).isEmpty()) {
                    return true;
                }
            }
            return false;
        }

        private void validateNewHandle() {
            if (closed) {
                throw new IllegalStateException(ERROR_BROKER_CLOSED);
            }
            if (subscribers.containsKey(id)) {
                throw new IllegalArgumentException(ERROR_SUBSCRIPTION_ID_IN_USE.formatted(id));
            }
        }

        private DependencyChanges installAttributeDependencies(Set<AttributeFinderInvocation> next,
                @Nullable Instant observedAt) {
            val toClose = new ArrayList<AttributeSubscription>();
            val pending = new LinkedHashMap<AttributeSubscription, PendingConnection>();
            for (val invocation : next) {
                if (!attributeSubscriptions.containsKey(invocation)) {
                    val attributeSubscription = attributeSubscriptionFor(invocation, observedAt);
                    attributeSubscriptions.put(invocation, attributeSubscription);
                    attributeSubscription.attach(this);
                    val pendingConnection = pendingConnections.get(attributeSubscription);
                    if (pendingConnection != null) {
                        pending.put(attributeSubscription, pendingConnection);
                    }
                }
            }
            val entries = attributeSubscriptions.entrySet().iterator();
            while (entries.hasNext()) {
                val entry = entries.next();
                if (!next.contains(entry.getKey())) {
                    val attributeSubscription = entry.getValue();
                    if (attributeSubscription.detach(this) <= 0 && closeIfUnused(attributeSubscription)) {
                        toClose.add(attributeSubscription);
                    }
                    deliveredBindings.remove(entry.getKey());
                    entries.remove();
                }
            }
            attributeDependencies = next;
            return new DependencyChanges(toClose, pending, needsNotification());
        }

    }

    /**
     * Internal handle implementation. Tied to its enclosing broker instance so that
     * {@code unload()} routes back to the
     * correct catalog and so that {@code swap()} can reject foreign handles.
     */
    final class PipHandleImpl implements PipHandle {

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
            unloadHandle(this);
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
