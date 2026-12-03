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
 * In-memory {@link AttributeBroker} backed by a runtime catalog of Policy
 * Information Points, with an optional
 * {@link AttributeRepository} attribute repository for invocations that have no matching
 * PIP.
 * <p>
 * Two surfaces on one object. Consumers use the {@link AttributeBroker}
 * interface (open / close, attribute binding callbacks).
 * Plugin engines and tests use {@link #load}, {@link #swap},
 * {@link PipHandle#unload} via the returned
 * {@link PipHandle} to change the catalog at runtime.
 * <p>
 * Catalog mutations are atomic. A failed {@link #load} or {@link #swap} leaves
 * the catalog unchanged. The collision
 * rule (no two specs of the same fully-qualified name and parameter shape) is
 * enforced at load time so resolution at
 * evaluation time is unambiguous.
 * <p>
 * Routing is fixed for each attribute subscription when it is created. A PIP match
 * produces an
 * {@link PolicyInformationPointAttributeSubscription} that observes the PIP
 * exclusively. A non-match produces an
 * {@link RepositoryAttributeSubscription} that observes the attribute repository. No attribute repository
 * yields a terminal UNDEFINED attribute
 * subscription. The PIP is authoritative for its invocations. A PIP's UNDEFINED
 * is propagated as UNDEFINED, never
 * silently replaced by the attribute repository.
 * <p>
 * Catalog selection and physical enrollment have distinct lifetimes. A catalog change
 * selects a source for every affected invocation under the routing lock. A prepared
 * source can take over only while its selection is still current. Until then the
 * previously admitted source serves the subscriber. At same-shape PIP replacement
 * its last observation carries forward until the replacement supplies a value.
 * A subscriber of an unloaded PIP retains its interest across attribute repository, including
 * the terminal UNDEFINED value when no repository is configured.
 * <p>
 * An open reserves all logical interests before calling a finder or enrolling at a repository.
 * Compatible openers share one physical enrollment. A normal open acknowledges enrollment of
 * its initial invocations before returning. A lazy notification reserves newly reached invocations and can finish
 * while their finders are opening, so an update of a known input can withdraw that interest.
 * Source code can open independent observations. A synchronous nested wait for an already
 * unfinished enrollment is rejected because its owner can depend on the calling source.
 * A notification requested on the stack of a source is delivered by an independent, coalescing worker.
 * <p>
 * Repository values use one observation per active PDP id.
 * A callback supplies a complete {@link RepositoryState}. The broker rejects
 * callbacks from retired observations and revisions no newer than the installed
 * view. Under its routing lock it installs every affected active projection,
 * including different timing or fresh variants of the same repository key.
 * Capturing a subscriber's input map uses that same lock. Thus no evaluation can
 * capture only half of a related repository update. Notifications are requested
 * after installation, outside the lock. The eventual notification may use an even
 * newer view if updates coalesce. An expiry worker requests these notifications on
 * each subscription's coalescer asynchronously so it can admit later expiries.
 * <p>
 * New repository attribute dependencies read from the installed complete view. Comparing
 * all active bindings is necessary when notifications skip intermediate
 * revisions: changes to a different invocation in an earlier revision still matter.
 * Binding generations distinguish renewal from an unrelated source update, so
 * unchanged invocations keep their existing observation timestamps. These timestamps
 * describe observation time, not source transaction identity.
 * <p>
 * Each subscriber has its own {@link CoalescingRunner}, which serializes callbacks
 * without a dedicated thread. The subscription captures a new input map before each notification.
 * Readiness is checked again at capture. First values of a new attribute dependency set
 * are collected together. Updates of values previously delivered to this
 * subscriber can start a partial notification while new invocations are still pending. The
 * subscriber must reevaluate from the root and report an incomplete result when
 * the available inputs do not suffice. Snapshot identities distinguish accepted
 * publications from already captured notifications, including equal-value
 * renewals under a fixed clock. These identities are private observation tokens,
 * not part of policy value equality. An absent invocation
 * in an available repository view supplies a fulfilled {@link Value#UNDEFINED}.
 * An unavailable view supplies an error value.
 * <p>
 * Source sharing uses compatible normalized invocations, not attribute names
 * alone. A fresh request creates a new attribute subscription instead of reusing
 * one at attachment time. A later non-fresh request can reuse that invocation.
 * Fresh is not an exclusive lifetime lease or a transaction boundary. Head
 * freezing belongs to the evaluation-side cache, not this broker. Zero-reference
 * invocations can remain alive for the configured grace period, allowing a new
 * subscriber to reuse them without reopening the source.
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

    private final ReentrantLock                                                lock                               = new ReentrantLock(
            true);
    private final Map<PipHandleImpl, List<StreamAttributeFinderSpecification>> handleSpecs                        = new LinkedHashMap<>();
    private final Map<AttributeFinderInvocation, List<AttributeSubscription>>  attributeSubscriptionsByInvocation = new HashMap<>();
    // The current attempt, even when two successive changes choose the same provider.
    private final Map<AttributeSubscription, SourceChange> changingSources = new HashMap<>();
    private final Map<AttributeSubscription, GracePeriod>  gracePeriods    = new HashMap<>();
    private final Map<String, Subscriber>                  subscribers     = new HashMap<>();

    // Private completions have only blocking waiters. No user continuation can run under the routing lock.
    private final Map<AttributeSubscription, Enrollment> openings = new IdentityHashMap<>();

    private record RoutingChanges(
            List<AttributeSubscription> retired,
            Map<AttributeSubscription, Enrollment> openings,
            boolean ready) {}

    /**
     * An attachment that a thread can wait for while its owner finishes it. The
     * owner is set under the routing lock before anyone can wait for it.
     */
    private abstract static class Attachment {
        @Nullable
        Thread owner;
    }

    private static final class Enrollment extends Attachment {
        final CompletableFuture<@Nullable RuntimeException> ready = new CompletableFuture<>();
        boolean                                             claimed;
    }

    // The attachment each waiting thread waits for. Guarded by the routing lock.
    private final Map<Thread, Attachment> waitingFor = new HashMap<>();

    private final Map<RepositoryRoute, RepositoryObservation> repositoryObservations = new HashMap<>();

    private final ScheduledExecutorService      gracePeriodScheduler;
    private final @Nullable AttributeRepository attributeRepository;
    private final InstantSource                 timestampSource;

    private final LogThrottle admissionFailureLog = new LogThrottle();
    private final LogThrottle clockFailureLog     = new LogThrottle();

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
     * As
     * {@link #PolicyInformationPointAttributeBroker(AttributeRepository)},
     * with an explicit source for
     * attribute value-arrival timestamps. The source is read whenever a value
     * enters an attribute subscription's mailbox, so
     * the attribute binding timestamp reflects arrival time, not read time.
     *
     * @param attributeRepository
     * repository that serves invocations with no matching PIP. {@code null} means
     * subscribers see UNDEFINED
     * for unmatched invocations.
     * @param timestampSource
     * source for value-arrival timestamps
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

    private record SourceChange(AttributeSubscription previous, @Nullable StreamAttributeFinderSpecification desired) {}

    /**
     * Caller holds the routing lock. A later change follows the desired catalog entry even
     * while its predecessor is still opening. Unrelated loads preserve an active PIP selection.
     */
    private List<SourceChange> selectChanges(
            Map<StreamAttributeFinderSpecification, StreamAttributeFinderSpecification> swapped,
            List<StreamAttributeFinderSpecification> evicted) {
        val changes = new ArrayList<SourceChange>();
        for (val attributeSubscription : allAttributeSubscriptions()) {
            val prior    = changingSources.get(attributeSubscription);
            val selected = prior == null ? attributeSubscription.sourceSpec() : prior.desired();
            val desired  = desiredSource(attributeSubscription, selected, swapped, evicted);
            if (desired == selected) {
                continue;
            }
            if (desired == attributeSubscription.sourceSpec() && !openings.containsKey(attributeSubscription)) {
                changingSources.remove(attributeSubscription);
            } else {
                val change = new SourceChange(attributeSubscription, desired);
                changingSources.put(attributeSubscription, change);
                changes.add(change);
            }
        }
        return changes;
    }

    private @Nullable StreamAttributeFinderSpecification desiredSource(AttributeSubscription attributeSubscription,
            @Nullable StreamAttributeFinderSpecification selected,
            Map<StreamAttributeFinderSpecification, StreamAttributeFinderSpecification> swapped,
            List<StreamAttributeFinderSpecification> evicted) {
        if (selected == null) {
            return resolve(attributeSubscription.invocation()).orElse(null);
        }
        val replacement = swapped.get(selected);
        if (replacement != null || evicted.contains(selected)) {
            return replacement;
        }
        return selected;
    }

    private void applyChange(SourceChange change) {
        val                   previous    = change.previous();
        val                   invocation  = previous.invocation();
        AttributeSubscription replacement = null;
        boolean               admitted;
        try {
            if (change.desired() != null) {
                replacement = newActivePipInvocation(invocation, change.desired());
            } else if (attributeRepository != null) {
                replacement = new RepositoryAttributeSubscription(invocation, this);
                replacement.start();
            } else {
                replacement = newTerminalAttributeSubscription(invocation);
            }
            admitted = replaceRoutes(previous, replacement, change);
        } catch (RuntimeException failure) {
            if (replacement != null) {
                release(replacement);
            }
            failAdmission(previous, null, change, failure);
            return;
        }
        if (!admitted) {
            release(replacement);
            return;
        }
        if (replacement instanceof PolicyInformationPointAttributeSubscription) {
            replacement.start();
        }
        release(previous);
        requestNotifications(replacement);
        reclaimIfOrphaned(replacement);
    }

    /**
     * Atomically replaces the specs registered by {@code oldHandle} with the specs
     * contributed by {@code newInstance}.
     * Attribute subscriptions whose source resolved through {@code oldHandle} are
     * rebound to the matching new spec without
     * publishing a transient value to their subscribers. Specs that exist in
     * {@code oldHandle} but have no shape match in
     * {@code newInstance} are evicted. Their attribute subscriptions migrate to the
     * attribute repository when one is configured,
     * otherwise their subscribers observe {@link Value#UNDEFINED} until a matching PIP is loaded. Specs new in
     * {@code newInstance} promote any existing repository-backed or terminal
     * attribute subscription that now resolves to them, exactly as {@link #load}
     * does, as well as serving future invocations.
     * <p>
     * Atomic: either the swap completes or the call throws and the catalog still
     * reflects {@code oldHandle}.
     *
     * @param oldHandle
     * the handle to replace (must currently be loaded)
     * @param newInstance
     * the replacement PIP instance
     *
     * @return a fresh handle for {@code newInstance}. {@code oldHandle} is marked
     * unloaded.
     *
     * @throws PipLoadException
     * on the same conditions as {@link #load}, plus when {@code oldHandle} is not
     * currently loaded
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

    private static SwapPlan buildSwapPlan(List<StreamAttributeFinderSpecification> oldSpecs,
            List<StreamAttributeFinderSpecification> newSpecs) {
        val swapped     = new LinkedHashMap<StreamAttributeFinderSpecification, StreamAttributeFinderSpecification>();
        val evictedOnly = new ArrayList<StreamAttributeFinderSpecification>();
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
            Map<StreamAttributeFinderSpecification, StreamAttributeFinderSpecification> swapped,
            List<StreamAttributeFinderSpecification> evictedOnly,
            List<StreamAttributeFinderSpecification> addedOnly) {}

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
    public Optional<StreamAttributeFinderSpecification> resolve(@NonNull AttributeFinderInvocation invocation) {
        lock.lock();

        try {
            StreamAttributeFinderSpecification exact   = null;
            StreamAttributeFinderSpecification varargs = null;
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
                subscription.awaitEnrollment(invocation);
            }
            lock.lock();
            try {
                subscription.enrolled = true;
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
        Collection<AttributeSubscription> activeToClose;
        val                               registrations = new HashMap<RepositoryRoute, AttributeRepository.StateRegistration>();
        lock.lock();

        try {
            closed        = true;
            activeToClose = new ArrayList<>(allAttributeSubscriptions());
            // Seal subscriptions under the activation lock before releasing any sources.
            for (val subscription : List.copyOf(subscribers.values())) {
                subscription.detachUnderLock();
            }
            // A route preparing a catalog handoff can have a lease before its backing is in the sharing index.
            repositoryObservations.forEach((route, observation) -> {
                if (observation.registration != null) {
                    registrations.put(route, observation.registration);
                }
                observation.opened.complete(null);
                observation.attributeSubscriptions.clear();
            });
            repositoryObservations.clear();
            openings.values().forEach(opening -> opening.ready.complete(null));
            openings.clear();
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
        for (val attributeSubscription : activeToClose) {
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

    private static List<StreamAttributeFinderSpecification> extractSpecs(Object instance, String namespace) {
        val specs = new ArrayList<StreamAttributeFinderSpecification>();
        for (Method method : instance.getClass().getMethods()) {
            if (!method.isAnnotationPresent(Attribute.class)
                    && !method.isAnnotationPresent(EnvironmentAttribute.class)) {
                continue;
            }
            try {
                val spec = StreamAttributeMethodSignatureProcessor.processAttributeMethod(instance, namespace, method);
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
    private void checkCollisions(String namespace, List<StreamAttributeFinderSpecification> newSpecs,
            List<StreamAttributeFinderSpecification> excludeFromCheck) {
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

    private static StreamAttributeFinderSpecification findShapeMatch(StreamAttributeFinderSpecification needle,
            List<StreamAttributeFinderSpecification> candidates) {
        for (val candidate : candidates) {
            if (sameShape(needle, candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static boolean sameShape(StreamAttributeFinderSpecification a, StreamAttributeFinderSpecification b) {
        return a.fullyQualifiedName().equals(b.fullyQualifiedName())
                && a.isEnvironmentAttribute() == b.isEnvironmentAttribute()
                && a.parameterTypes().size() == b.parameterTypes().size()
                && a.hasVariableNumberOfArguments() == b.hasVariableNumberOfArguments();
    }

    private static String shapeOf(StreamAttributeFinderSpecification spec) {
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
        val                   spec = resolve(invocationKey).orElse(null);
        AttributeSubscription attributeSubscription;
        if (spec == null && attributeRepository != null) {
            attributeSubscription = new RepositoryAttributeSubscription(invocationKey, this);
        } else {
            attributeSubscription = unstartedPip(invocationKey, spec);
        }
        attributeSubscriptions.add(attributeSubscription);
        if (!(attributeSubscription instanceof RepositoryAttributeSubscription repo && observedAt != null
                && bindFromRepositoryState(repo, observedAt))) {
            openings.put(attributeSubscription, new Enrollment());
        }
        return attributeSubscription;
    }

    /** A provisional cold source cannot contribute data until its enrollment wins admission. */
    private Optional<AttributeBinding> admittedAttributeBinding(AttributeSubscription attributeSubscription) {
        return openings.containsKey(attributeSubscription) ? Optional.empty()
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

    private PolicyInformationPointAttributeSubscription unstartedPip(AttributeFinderInvocation invocation,
            @Nullable StreamAttributeFinderSpecification spec) {
        val holder = new PolicyInformationPointAttributeSubscription[1];
        holder[0] = new PolicyInformationPointAttributeSubscription(invocation, null, spec, this::observationTime,
                value -> requestNotifications(holder[0]), lock);
        return holder[0];
    }

    private static void release(AttributeSubscription attributeSubscription) {
        AttributeSourceCall.invoke(() -> {
            attributeSubscription.close();
            return null;
        });
    }

    /**
     * Waits until {@code attachment} is finished. A thread may wait for an
     * attachment that another thread finishes, also from inside an attribute
     * source. It must not wait if the owner of the attachment waits, directly or
     * through other threads, for this thread: that is a cycle of attribute
     * dependencies, which would never finish. Checking the chain and entering
     * this thread into it happen under the routing lock, so of two threads that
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

    /** Initial callers acknowledge enrollment. A lazy reconciliation only reserves a worker. */
    private void enroll(AttributeSubscription attributeSubscription, Enrollment opening, boolean wait) {
        val     onThisStack = wait && AttributeSourceCall.active();
        @Nullable
        Thread  worker      = null;
        boolean claim;
        lock.lock();
        try {
            if (openings.get(attributeSubscription) != opening) {
                return;
            }
            claim           = !opening.claimed;
            opening.claimed = true;
            if (claim) {
                // An independent, unclaimed nested source can be prepared on this stack.
                if (onThisStack) {
                    opening.owner = Thread.currentThread();
                } else {
                    worker        = Thread.ofVirtual()
                            .unstarted(() -> finishEnrollment(attributeSubscription, opening));
                    opening.owner = worker;
                }
            }
        } finally {
            lock.unlock();
        }
        if (worker != null) {
            worker.start();
        } else if (claim) {
            finishEnrollment(attributeSubscription, opening);
        }
        if (wait) {
            awaitAttachment(opening, opening.ready);
        }
    }

    private void finishEnrollment(AttributeSubscription attributeSubscription, Enrollment opening) {
        try {
            prepare(attributeSubscription, opening);
            lock.lock();
            try {
                if (!changingSources.containsKey(attributeSubscription)
                        && openings.remove(attributeSubscription, opening)) {
                    opening.ready.complete(null);
                }
            } finally {
                lock.unlock();
            }
            requestNotifications(attributeSubscription);
        } catch (RuntimeException failure) {
            failAdmission(attributeSubscription, opening, null, failure);
        }
    }

    private void prepare(AttributeSubscription attributeSubscription, Enrollment opening) {
        if (!(attributeSubscription instanceof PolicyInformationPointAttributeSubscription pip)) {
            attributeSubscription.start();
            return;
        }
        val spec = pip.sourceSpec();
        if (spec == null) {
            pip.publishImmediate(Value.UNDEFINED);
            return;
        }
        val     invocation = attributeSubscription.invocation();
        val     prepared   = AttributeSourceCall.invoke(() -> new ResilientWrappedAttributeFinder(invocation,
                openSyncFirstThenLazy(innerStreamSupplier(spec, invocation)), false));
        boolean accepted;
        lock.lock();
        try {
            accepted = openings.get(attributeSubscription) == opening
                    && !changingSources.containsKey(attributeSubscription) && !closed;
            if (accepted) {
                pip.installPrepared(prepared);
            }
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
     * A PIP source that is to take the place of another source. Whether there is an
     * observation to keep is known only when it takes that place, so until then it
     * withholds the absence of a first value.
     */
    private PolicyInformationPointAttributeSubscription newActivePipInvocation(AttributeFinderInvocation invocation,
            StreamAttributeFinderSpecification spec) {
        val attributeSubscription = unstartedPip(invocation, spec);
        attributeSubscription
                .installPrepared(AttributeSourceCall.invoke(() -> new ResilientWrappedAttributeFinder(invocation,
                        openSyncFirstThenLazy(innerStreamSupplier(spec, invocation)), true)));
        return attributeSubscription;
    }

    /**
     * Wraps {@code supplier} so the first call returns a stream opened
     * synchronously on the current (broker) thread,
     * and every subsequent call delegates to {@code supplier} directly. The
     * synchronous first open lets PIPs register
     * subscribers, open connections, and take other setup side effects before this
     * method returns, so values emitted on
     * the PIP side land on a registered subscriber rather than being dropped.
     * <p>
     * If the synchronous first open throws (transient connect-time failure), the
     * wrapper stores no cached first. The
     * AttributeStream is still constructed, and the pump's first cycle re-invokes
     * the supplier where the exception
     * propagates into the retry burst. Without this, broker.open / load / swap
     * would surface the transient failure on
     * the caller's thread instead of recovering under backoff.
     * <p>
     * The wrapper is {@link AutoCloseable} so the subscriber (the AttributeStream)
     * can release the synchronously-opened
     * stream if it is closed before the pump consumed it. Without this, fast
     * activate-then-deactivate churn leaks PIP
     * streams nobody drains.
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
                // An Error of a PIP, such as a missing class, is retried by the pump and reaches the subscribers as an
                // error value.
                log.debug("Synchronous first open threw; pump will retry: {}", e.getMessage());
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

    private record RepositoryRoute(String pdpId) {
        RepositoryRoute(AttributeFinderInvocation invocation) {
            this(invocation.pdpId());
        }
    }

    private static final class RepositoryObservation extends Attachment {
        final Set<RepositoryAttributeSubscription>          attributeSubscriptions = new HashSet<>();
        final CompletableFuture<@Nullable RuntimeException> opened                 = new CompletableFuture<>();
        AttributeRepository.@Nullable StateRegistration     registration;
        @Nullable
        RepositoryState                                     latest;
        @Nullable
        Instant                                             observedAt;
    }

    /** An additional projection joins the latest accepted complete view under the capture lock. */
    private boolean bindFromRepositoryState(RepositoryAttributeSubscription attributeSubscription, Instant observedAt) {
        val observation = repositoryObservations.get(new RepositoryRoute(attributeSubscription.invocation()));
        if (observation == null || observation.registration == null) {
            return false;
        }
        observation.attributeSubscriptions.add(attributeSubscription);
        attributeSubscription.install(observation.latest, observedAt);
        return true;
    }

    void startRepositoryInvocation(RepositoryAttributeSubscription attributeSubscription) {
        val                   route = new RepositoryRoute(attributeSubscription.invocation());
        RepositoryObservation observation;
        boolean               acquire;
        lock.lock();
        try {
            if (closed || attributeSubscription.isClosed() || attributeRepository == null) {
                return;
            }
            observation = repositoryObservations.get(route);
            acquire     = observation == null;
            if (acquire) {
                observation       = new RepositoryObservation();
                observation.owner = Thread.currentThread();
                repositoryObservations.put(route, observation);
            }
            observation.attributeSubscriptions.add(attributeSubscription);

        } finally {
            lock.unlock();
        }
        if (acquire) {
            acquireRepository(route, observation);
        }
        awaitAttachment(observation, observation.opened);
        if (!acquire) {
            val observedAt = observationTimeOrEpoch();
            lock.lock();
            try {
                if (!attributeSubscription.isClosed() && repositoryObservations.get(route) == observation
                        && observation.registration != null) {
                    attributeSubscription.install(observation.latest, observedAt);
                }
            } finally {
                lock.unlock();
            }
        }
        requestNotifications(attributeSubscription);
    }

    private void acquireRepository(RepositoryRoute route, RepositoryObservation observation) {
        AttributeRepository.StateRegistration candidate = null;
        try {
            val listener = new AttributeRepository.StateListener(
                    state -> applyRepositoryState(route, observation, state, Subscriber::requestNotification),
                    state -> applyRepositoryState(route, observation, state, Subscriber::requestNotificationAsync));
            candidate = AttributeSourceCall.invoke(() -> attributeRepository.observeState(route.pdpId(), listener));
            val lease   = candidate;
            val initial = AttributeSourceCall.invoke(lease::initialState);
            listener.accept(initial);
            Set<Subscriber> affected = Set.of();
            lock.lock();
            try {
                if (!closed && repositoryObservations.get(route) == observation) {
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
            failRepository(route, observation, failure);
        } catch (Error failure) {
            // Without this, readers waiting for the registration would wait forever.
            failRepository(route, observation,
                    new IllegalStateException(ERROR_REPOSITORY_FAILED.formatted(failure), failure));
        } finally {
            if (candidate != null) {
                closeRegistration(route, candidate);
            }
        }
    }

    private boolean newer(RepositoryRoute route, RepositoryObservation observation, RepositoryState state) {
        return !closed && repositoryObservations.get(route) == observation
                && (observation.latest == null || state.revision() > observation.latest.revision());
    }

    private void applyRepositoryState(RepositoryRoute route, RepositoryObservation observation, RepositoryState next,
            Consumer<Subscriber> notifySubscriber) {
        lock.lock();
        try {
            if (!newer(route, observation, next)) {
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
            if (!newer(route, observation, next)) {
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
        for (val attributeSubscription : observation.attributeSubscriptions) {
            if (attributeSubscription.install(observation.latest, observation.observedAt)) {
                affected.addAll(attributeSubscription.subscribers());
            }
        }
        affected.removeIf(subscription -> !subscription.needsNotification());
        return affected;
    }

    /**
     * A repository route that cannot be registered is not a reason to end a
     * subscription. Every invocation the route serves observes an error value. A
     * repository reports an outage as an unavailable view, so this is reached only
     * by a repository that throws against its contract.
     */
    private void failRepository(RepositoryRoute route, RepositoryObservation observation, RuntimeException failure) {
        val                                   observedAt    = observationTimeOrEpoch();
        val                                   retired       = new ArrayList<AttributeSubscription>();
        val                                   substitutions = new ArrayList<Substitution>();
        AttributeRepository.StateRegistration registration;
        lock.lock();
        try {
            if (closed || repositoryObservations.get(route) != observation) {
                return;
            }
            repositoryObservations.remove(route);
            registration = observation.registration;
            observation.opened.complete(failure);
            for (val attributeSubscription : observation.attributeSubscriptions) {
                // A projection that is still being prepared for a catalog handoff is not
                // resident. Its handoff is refused and fails the source it would replace.
                attributeSubscription.retire(failure);
                if (isResident(attributeSubscription)) {
                    substitutions.add(substituteFailed(attributeSubscription, failure, observedAt, true));
                    retired.add(attributeSubscription);
                }
            }
            observation.attributeSubscriptions.clear();
            observation.registration = null;
        } finally {
            lock.unlock();
        }
        retired.forEach(PolicyInformationPointAttributeBroker::release);
        substitutions.forEach(substitution -> admit(substitution, failure));
        if (registration != null) {
            closeRegistration(route, registration);
        }
    }

    private void closeRegistration(RepositoryRoute route, AttributeRepository.StateRegistration registration) {
        try {
            AttributeSourceCall.invoke(() -> {
                registration.close();
                return null;
            });
        } catch (RuntimeException failure) {
            log.error(ERROR_REPOSITORY_CLOSE, route.pdpId(), failure);
        }
    }

    /**
     * Retires the route's observation when its final active projection closes.
     * Remove its identity under the routing lock before detaching, so a callback
     * already in flight cannot revive the retired view. Other active repository
     * invocations on the route keep their shared observation.
     */
    void stopRepositoryInvocation(RepositoryAttributeSubscription attributeSubscription) {
        AttributeRepository.StateRegistration toClose = null;
        lock.lock();
        try {
            val route       = new RepositoryRoute(attributeSubscription.invocation());
            val observation = repositoryObservations.get(route);
            if (observation != null && observation.attributeSubscriptions.remove(attributeSubscription)
                    && observation.attributeSubscriptions.isEmpty()) {
                repositoryObservations.remove(route);
                observation.opened.complete(null);
                toClose = observation.registration;
            }
        } finally {
            lock.unlock();
        }
        if (toClose != null) {
            closeRegistration(new RepositoryRoute(attributeSubscription.invocation()), toClose);
        }
    }

    private PolicyInformationPointAttributeSubscription newTerminalAttributeSubscription(
            AttributeFinderInvocation normalized) {
        val terminal = unstartedPip(normalized, null);
        terminal.publishImmediate(Value.UNDEFINED);
        return terminal;
    }

    /**
     * A source that cannot be attached is not a reason to end a subscription. Only
     * while the failed producer or enrollment still owns the selected source, its
     * subscribers move to a substitute that holds the failure as an error value.
     */
    private void failAdmission(AttributeSubscription attributeSubscription, @Nullable Enrollment expected,
            @Nullable SourceChange selection, RuntimeException failure) {
        val          observedAt = observationTimeOrEpoch();
        Substitution substitution;
        lock.lock();
        try {
            if (!isResident(attributeSubscription)
                    || expected != null && openings.get(attributeSubscription) != expected
                    || (expected != null || selection != null)
                            && changingSources.get(attributeSubscription) != selection) {
                return;
            }
            // A change of the source that failed itself is not carried over: it would fail again.
            substitution = substituteFailed(attributeSubscription, failure, observedAt, selection == null);
        } finally {
            lock.unlock();
        }
        release(attributeSubscription);
        admit(substitution, failure);
    }

    /** Caller holds the routing lock. */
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
     * A substitute in place of a source that could not be attached, and the change
     * of the source that was under way for that source.
     */
    private record Substitution(AttributeSubscription substitute, @Nullable SourceChange pending) {}

    /**
     * Caller holds the routing lock, and {@code attributeSubscription} is resident. The substitute
     * has no source. It holds the failure as an error value and takes over the
     * place and the subscribers of {@code attributeSubscription}. A change of the source
     * that was under way for {@code attributeSubscription} is carried over to the substitute if
     * {@code carryPendingChange} is set. Otherwise the source is selected anew when
     * a PIP for the attribute is loaded, or for a subscriber that attaches after the
     * substitute was retired.
     */
    private Substitution substituteFailed(AttributeSubscription attributeSubscription, RuntimeException failure,
            Instant observedAt, boolean carryPendingChange) {
        val invocation = attributeSubscription.invocation();
        val substitute = unstartedPip(invocation, null);
        substitute.retainObservation(Optional.of(new AttributeBinding(Value.error(failure), observedAt)));
        val opening = openings.remove(attributeSubscription);
        if (opening != null) {
            opening.ready.complete(null);
        }
        val          underWay = changingSources.remove(attributeSubscription);
        SourceChange pending  = null;
        if (carryPendingChange && underWay != null) {
            pending = new SourceChange(substitute, underWay.desired());
            changingSources.put(substitute, pending);
        }
        cancelGracePeriod(attributeSubscription);
        val residents = attributeSubscriptionsByInvocation.get(invocation);
        residents.set(residents.indexOf(attributeSubscription), substitute);
        reroute(attributeSubscription, substitute);
        return new Substitution(substitute, pending);
    }

    /**
     * Lets the subscribers of a substitute see its error value and completes the
     * change of the source it took over. Called without the routing lock.
     */
    private void admit(Substitution substitution, RuntimeException failure) {
        val substitute = substitution.substitute();
        if (admissionFailureLog.isDue()) {
            log.error(ERROR_SOURCE_NOT_ATTACHED, substitute.invocation().attributeName().full(), failure.getMessage(),
                    failure);
        }
        requestNotifications(substitute);
        val pending = substitution.pending();
        if (pending == null) {
            reclaimIfOrphaned(substitute);
        } else {
            Thread.startVirtualThread(() -> {
                applyChange(pending);
                reclaimIfOrphaned(substitute);
            });
        }
    }

    /** Caller holds the routing lock. Moves every subscriber of {@code previous} to {@code replacement}. */
    private static void reroute(AttributeSubscription previous, AttributeSubscription replacement) {
        val subscribersSnapshot = new ArrayList<>(previous.subscribers());
        for (val subscriber : subscribersSnapshot) {
            for (val entry : subscriber.attributeSubscriptions.entrySet()) {
                if (entry.getValue() == previous) {
                    entry.setValue(replacement);
                    previous.detach(subscriber);
                    replacement.attach(subscriber);
                }
            }
        }
    }

    /**
     * Replaces {@code previous} with {@code replacement} in the per-invocation list
     * and in every subscribed subscriber's
     * routing table. A prepared repository projection must still belong to a live
     * registration at this point. Subscriber refcount is preserved across the swap.
     * <p>
     * Used by catalog mutations to re-route attribute subscriptions when their source
     * changes. {@link #load} promotes
     * repository-backed or terminal attribute subscriptions to PIP-backed ones.
     * {@link #swap} or {@link PipHandle#unload}
     * demotes PIP-backed attribute subscriptions whose spec is gone to repository-backed
     * or terminal.
     */
    private boolean replaceRoutes(AttributeSubscription previous, AttributeSubscription replacement,
            SourceChange change) {
        lock.lock();
        try {
            if (closed || changingSources.get(previous) != change) {
                return false;
            }
            val residents = attributeSubscriptionsByInvocation.get(previous.invocation());
            if (residents == null) {
                return false;
            }
            val index = residents.indexOf(previous);
            if (index < 0) {
                return false;
            }
            if (replacement instanceof RepositoryAttributeSubscription repository) {
                repository.checkAdmission();
            }
            // A change of the source never takes the value of an attribute away. Whatever
            // the previous source delivered, a value of a PIP or of the repository, the
            // absence of a source or a failure, stays until the new PIP delivers.
            if (replacement instanceof PolicyInformationPointAttributeSubscription pip
                    && replacement.sourceSpec() != null) {
                pip.takeOver(admittedAttributeBinding(previous));
            }
            changingSources.remove(previous);
            residents.set(index, replacement);
            val opening = openings.remove(previous);
            if (opening != null) {
                opening.ready.complete(null);
            }
            cancelGracePeriod(previous);
            reroute(previous, replacement);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** A catalog handoff during a grace interval can create a replacement with no subscriber. */
    private void reclaimIfOrphaned(AttributeSubscription attributeSubscription) {
        boolean releaseNow;
        lock.lock();
        try {
            releaseNow = retireIfUnused(attributeSubscription);
        } finally {
            lock.unlock();
        }
        if (releaseNow) {
            release(attributeSubscription);
        }
    }

    /** Drops zero-grace ownership in the same transition as the last detach. */
    private boolean retireIfUnused(AttributeSubscription attributeSubscription) {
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
     * Builds the inner-stream supplier that {@link ResilientWrappedAttributeFinder} calls at the
     * start of each cycle. Lets invoke-time
     * {@link RuntimeException}s propagate so the retry/burst logic in
     * {@link ResilientWrappedAttributeFinder#attemptWithRetries} treats
     * an open-time failure the same as a mid-stream failure (failed attempt,
     * jittered backoff, eventual
     * retries-exhausted ErrorValue). A transient connect-time error (MQTT broker
     * briefly down, HTTP 503 on send)
     * recovers on the same schedule as a transient mid-stream error.
     */
    private static Supplier<Stream<Value>> innerStreamSupplier(StreamAttributeFinderSpecification spec,
            AttributeFinderInvocation invocation) {
        return () -> AttributeSourceCall.invoke(() -> spec.attributeFinder().invoke(invocation));
    }

    /**
     * Returns an attribute binding of every live attribute subscription across all per-invocation
     * lists. Caller holds the broker lock.
     */
    private List<AttributeSubscription> allAttributeSubscriptions() {
        val everyActive = new ArrayList<AttributeSubscription>();
        for (val attributeSubscriptions : attributeSubscriptionsByInvocation.values()) {
            everyActive.addAll(attributeSubscriptions);
        }
        return everyActive;
    }

    /**
     * Caller holds the broker lock. Removes the attribute subscription from its
     * invocation's list, dropping the list itself
     * when it becomes empty.
     */
    private void removeFromList(AttributeSubscription attributeSubscription) {
        val opening = openings.remove(attributeSubscription);
        if (opening != null) {
            opening.ready.complete(null);
        }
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
     * Called by an {@link AttributeSubscription} on each value publication. Iterates
     * only this attribute subscription's own
     * subscriber set (a reverse index maintained by attach/detach), so dispatch is
     * O(subscribers-of-this-attribute-subscription), not O(all-subscribers).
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
        List<StreamAttributeFinderSpecification> evicted;
        List<SourceChange>                       changes;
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
     * Subscription handle for one subscriber. Owns the per-subscriber routing table,
     * the previously delivered inputs, and the callback.
     * Serializes the notifications through a {@link CoalescingRunner}: rapid
     * publishes during a notification that is under way collapse into one
     * further notification afterwards, against the latest attribute bindings.
     */
    final class Subscriber implements AttributeDependenciesSubscription {

        final String                                          id;
        final CoalescingRunner                                coalescer;
        final AttributeBindingsListener                       listener;
        Set<AttributeFinderInvocation>                        attributeDependencies;
        Map<AttributeFinderInvocation, AttributeSubscription> attributeSubscriptions = new HashMap<>();
        boolean                                               subscriptionClosed     = false;

        private boolean opening = true;
        private boolean enrolled;

        private void awaitEnrollment(AttributeFinderInvocation invocation) {
            while (true) {
                AttributeSubscription attributeSubscription;
                Enrollment            pending;
                lock.lock();
                try {
                    attributeSubscription = attributeSubscriptions.get(invocation);
                    pending               = openings.get(attributeSubscription);
                } finally {
                    lock.unlock();
                }
                if (pending == null) {
                    return;
                }
                enroll(attributeSubscription, pending, true);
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
                if (attributeSubscription.detach(this) <= 0 && retireIfUnused(attributeSubscription)) {
                    zeroed.add(attributeSubscription);
                }
            }
            attributeSubscriptions.clear();
            deliveredBindings.clear();
            attributeDependencies = Set.of();
            return zeroed;
        }

        /**
         * Caller holds the routing lock. First values wait for the entire current
         * set. A new observation of a previously delivered live invocation can start a
         * partial notification. The identity of an attribute binding distinguishes renewals even when the
         * value and clock are equal, and suppresses already captured notifications.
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
                        : admittedAttributeBinding(attributeSubscription).orElse(null);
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
         * Captures this subscriber's registered invocations. The caller holds the routing
         * lock. Repository projections move together under that lock, and the
         * immutable result stays fixed after the lock is released. This is a
         * notification's input subset, not the entire repository view. A newly
         * discovered invocation enters a subsequent notification through attribute dependency handling.
         * PIP admissions use the same lock. Sample each physical invocation once,
         * including a pending one, so aliases share the observation and timestamp.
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
                                PolicyInformationPointAttributeBroker.this::admittedAttributeBinding)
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
         * Runs one serialized notification. Recheck closure and readiness under the
         * capture lock. Remember the actual inputs before invoking the callback,
         * so an update during evaluation survives discovery of missing invocations.
         * Capture current inputs, release the lock, invoke the
         * evaluator, then reconcile its full attribute dependency set. An in-flight notification
         * keeps its captured inputs even if newer values arrive meanwhile.
         */
        private void notifySubscriber() {
            Map<AttributeFinderInvocation, AttributeBinding> bindingsByInvocation;
            lock.lock();
            try {
                if (subscriptionClosed || opening && !enrolled) {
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
                // Engine invariant: the callback must never throw. Defensive backstop -
                // log loudly and survive. Never propagate onto this shared dispatch thread.
                logRateLimited(() -> log.error(ERROR_LISTENER_THREW, id, e.getMessage(), e));
                return;
            }
            if (nextAttributeDependencies == null || nextAttributeDependencies.isEmpty()) {
                // Engine invariant: the callback must return a non-empty dep set. Defensive
                // backstop. Log loudly, keep the current dep set, and never throw onto this
                // thread.
                logRateLimited(() -> log.error(ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_INVALID, id));
                return;
            }
            try {
                applyAttributeDependencies(Set.copyOf(nextAttributeDependencies));
            } catch (RuntimeException e) {
                // Engine invariant: reconciling routes must never throw. Defensive backstop -
                // log loudly and survive with the routes that are in place.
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
         * Reconciles the full set returned by this notification, not a delta. New invocations
         * attach to current sources. Recheck readiness after the set changes:
         * a complete first-value set or an update of a retained known invocation can
         * complete lazy discovery without another source notification. Removed invocations release this
         * subscriber's references and do not by themselves request another notification.
         */
        private void applyAttributeDependencies(Set<AttributeFinderInvocation> nextAttributeDependencies) {
            val changes = reconcile(nextAttributeDependencies, false);
            if (changes == null) {
                return;
            }
            for (val attributeSubscription : changes.retired()) {
                Thread.startVirtualThread(() -> release(attributeSubscription));
            }
            changes.openings()
                    .forEach((attributeSubscription, pending) -> enroll(attributeSubscription, pending, false));
            if (changes.ready()) {
                requestNotification();
            }
        }

        /**
         * Both initial interest and a returned attribute dependency set use the same atomic routing transition.
         * A newly attached projection of a live repository route needs a first-observation time.
         * Release the routing lock before sampling. After reacquiring it, recheck the handle, the
         * source selection and the need for the timestamp.
         */
        private @Nullable RoutingChanges reconcile(Set<AttributeFinderInvocation> next, boolean initial) {
            Instant observedAt = null;
            while (true) {
                lock.lock();
                try {
                    if (initial) {
                        validateNewHandle();
                    } else if (closed || subscriptionClosed || next.equals(attributeDependencies)) {
                        return null;
                    }
                    if (observedAt != null || !needsProjectionTime(next)) {
                        if (initial) {
                            subscribers.put(id, this);
                        }
                        return installRoutes(next, observedAt);
                    }
                } finally {
                    lock.unlock();
                }
                observedAt = observationTimeOrEpoch();
            }
        }

        private boolean needsProjectionTime(Set<AttributeFinderInvocation> invocations) {
            if (closed || subscriptionClosed || repositoryObservations.isEmpty()) {
                return false;
            }
            for (val invocation : invocations) {
                if (attributeSubscriptions.containsKey(invocation)) {
                    continue;
                }
                val invocationKey = invocationKey(invocation);
                val route         = repositoryObservations.get(new RepositoryRoute(invocationKey));
                if (route != null && route.registration != null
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

        private RoutingChanges installRoutes(Set<AttributeFinderInvocation> next, @Nullable Instant observedAt) {
            val retired = new ArrayList<AttributeSubscription>();
            val pending = new LinkedHashMap<AttributeSubscription, Enrollment>();
            for (val invocation : next) {
                if (!attributeSubscriptions.containsKey(invocation)) {
                    val attributeSubscription = attributeSubscriptionFor(invocation, observedAt);
                    attributeSubscriptions.put(invocation, attributeSubscription);
                    attributeSubscription.attach(this);
                    val enrollment = openings.get(attributeSubscription);
                    if (enrollment != null) {
                        pending.put(attributeSubscription, enrollment);
                    }
                }
            }
            val entries = attributeSubscriptions.entrySet().iterator();
            while (entries.hasNext()) {
                val entry = entries.next();
                if (!next.contains(entry.getKey())) {
                    val attributeSubscription = entry.getValue();
                    if (attributeSubscription.detach(this) <= 0 && retireIfUnused(attributeSubscription)) {
                        retired.add(attributeSubscription);
                    }
                    deliveredBindings.remove(entry.getKey());
                    entries.remove();
                }
            }
            attributeDependencies = next;
            return new RoutingChanges(retired, pending, needsNotification());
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
