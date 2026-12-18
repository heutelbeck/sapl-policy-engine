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

import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.model.AttributeBinding;
import io.sapl.api.model.Value;
import io.sapl.api.shared.BlankText;
import io.sapl.attributes.broker.AttributeBroker;
import io.sapl.attributes.broker.AttributeBindingsListener;
import io.sapl.test.MockingFunctionBroker.ArgumentMatcher;
import io.sapl.test.MockingFunctionBroker.ArgumentMatchers;
import io.sapl.test.TestFailure.Target;
import io.sapl.test.TestFailure.VerificationFailure;
import io.sapl.test.verification.AttributeInvocationRecord;
import io.sapl.test.verification.MockVerificationError;
import io.sapl.test.verification.Times;
import lombok.NonNull;
import lombok.val;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * {@link AttributeBroker} mocking facility for tests. Mocks are
 * registered against attribute name + matchers + entity matcher.
 * Values are emitted via {@link #emit(String, Value)} keyed by
 * mockId. Invocations are recorded for after-the-fact verification.
 * <p>
 * PIP-aware gate semantic: mock registration acts as a PIP registration
 * (gate stays closed until a value lands via {@link #emit}, unless an
 * initial value was supplied at mock registration). Explicit
 * {@link #register(String)} and {@link #register(String, Value)} cover
 * non-mock attribute names. Keys with no mock, no delegate, and no
 * explicit registration auto-materialise as {@link Value#UNDEFINED} so
 * the gate opens deterministically rather than hanging silently.
 * <p>
 * Re-fire on dep growth: when a callback returns expanded attribute dependencies,
 * any newly added auto-fills (UNDEFINED for unregistered, primed value
 * for registered-with-initial, mock current value for matched mocks)
 * cause the callback to fire once more so the consumer observes the
 * new mailbox state, provided the gate is open after the new bindings.
 * <p>
 * State mutations and reads are guarded by a private lock of the broker.
 * Callbacks fire outside the lock so consumer-side close, evaluation,
 * or follow-on broker operations don't re-enter under the lock.
 */
public final class MockingAttributeBroker implements AttributeBroker {

    static final String ERROR_ARGUMENTS_MUST_USE_ARGS               = "Arguments must be created via args().";
    static final String ERROR_MOCK_ID_ALREADY_REGISTERED            = "Mock ID '%s' is already registered.";
    static final String ERROR_MOCK_ID_BLANK                         = "Mock ID must not be blank.";
    static final String ERROR_NO_MOCK_FOR_ID                        = "No mock registered with ID '%s'.";
    static final String ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_EMPTY = "Subscription %s returned no attribute dependencies. Close the subscription from outside instead.";
    static final String ERROR_VERIFICATION_FAILED                   = "Attribute verification failed for '%s'.%n";
    static final String ERROR_VERIFICATION_NO_INVOCATIONS           = "%nNo invocations of '%s' were recorded.";
    static final String ERROR_VERIFICATION_RECORDED                 = "%nRecorded invocations of '%s':";

    private final Map<String, AttributeMock>                       mocksById            = new HashMap<>();
    private final Map<String, List<AttributeMock>>                 mocksByName          = new HashMap<>();
    private final Map<String, Value>                               currentValueByMockId = new HashMap<>();
    private final Map<AttributeFinderInvocation, AttributeBinding> mailbox              = new HashMap<>();
    private final Map<AttributeFinderInvocation, String>           keyToMockId          = new HashMap<>();
    private final Map<AttributeFinderInvocation, ForwardEntry>     forwards             = new HashMap<>();
    private final Set<SubscriptionImpl>                            subs                 = new LinkedHashSet<>();
    private final Map<String, @Nullable Value>                     registeredPips       = new HashMap<>();
    private final List<AttributeInvocationRecord>                  invocations          = new CopyOnWriteArrayList<>();
    private final AtomicLong                                       sequenceCounter      = new AtomicLong(0);
    private final Object                                           lock                 = new Object();
    private AttributeBroker                                        delegate;

    /**
     * Sets the broker that serves attributes for which no mock is registered.
     *
     * @param delegate the broker for attributes without a mock
     */
    public void setDelegate(AttributeBroker delegate) {
        this.delegate = delegate;
    }

    /**
     * Register a non-mock PIP for {@code attributeName}. Subsequent
     * subscriptions whose dep set contains keys with this name leave
     * those keys unbound (gate stays closed for that key) until a
     * publish-equivalent value arrives.
     *
     * @param attributeName the fully qualified attribute name
     */
    public void register(String attributeName) {
        synchronized (lock) {
            registeredPips.put(attributeName, null);
        }
    }

    /**
     * Register a non-mock PIP for {@code attributeName} with an
     * initial value. Subscriptions whose dep set contains keys with
     * this name see the initial value in the mailbox at bind time.
     *
     * @param attributeName the fully qualified attribute name
     * @param initialValue the value bound before the first publication
     */
    public void register(String attributeName, Value initialValue) {
        synchronized (lock) {
            registeredPips.put(attributeName, initialValue);
        }
    }

    /**
     * Registers a mock for an environment attribute without an initial value.
     *
     * @param mockId the unique ID used to emit values to the mock
     * @param attributeName the fully qualified attribute name
     * @param arguments the argument matchers created via args()
     * @throws IllegalArgumentException if the mock ID is blank or already
     * registered, or the arguments were not created via args()
     */
    public void mockEnvironmentAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull SaplTestFixture.Parameters arguments) {
        synchronized (lock) {
            mockEnvironmentAttribute(mockId, attributeName, arguments, null);
        }
    }

    /**
     * Registers a mock for an environment attribute.
     *
     * @param mockId the unique ID used to emit values to the mock
     * @param attributeName the fully qualified attribute name
     * @param arguments the argument matchers created via args()
     * @param initialValue the value of the mock before the first emission, or
     * null for none
     * @throws IllegalArgumentException if the mock ID is blank or already
     * registered, or the arguments were not created via args()
     */
    public void mockEnvironmentAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull SaplTestFixture.Parameters arguments, Value initialValue) {
        synchronized (lock) {
            validateMockId(mockId);
            if (!(arguments instanceof ArgumentMatchers(List<ArgumentMatcher> matchers))) {
                throw new IllegalArgumentException(ERROR_ARGUMENTS_MUST_USE_ARGS);
            }
            registerMock(attributeName, new AttributeMock(mockId, null, matchers, true), initialValue);
        }
    }

    /**
     * Registers a mock for an entity attribute without an initial value.
     *
     * @param mockId the unique ID used to emit values to the mock
     * @param attributeName the fully qualified attribute name
     * @param entityMatcher the matcher for the entity the attribute is accessed
     * on
     * @param arguments the argument matchers created via args()
     * @throws IllegalArgumentException if the mock ID is blank or already
     * registered, or the arguments were not created via args()
     */
    public void mockAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull ArgumentMatcher entityMatcher, @NonNull SaplTestFixture.Parameters arguments) {
        synchronized (lock) {
            mockAttribute(mockId, attributeName, entityMatcher, arguments, null);
        }
    }

    /**
     * Registers a mock for an entity attribute.
     *
     * @param mockId the unique ID used to emit values to the mock
     * @param attributeName the fully qualified attribute name
     * @param entityMatcher the matcher for the entity the attribute is accessed
     * on
     * @param arguments the argument matchers created via args()
     * @param initialValue the value of the mock before the first emission, or
     * null for none
     * @throws IllegalArgumentException if the mock ID is blank or already
     * registered, or the arguments were not created via args()
     */
    public void mockAttribute(@NonNull String mockId, @NonNull String attributeName,
            @NonNull ArgumentMatcher entityMatcher, @NonNull SaplTestFixture.Parameters arguments, Value initialValue) {
        synchronized (lock) {
            validateMockId(mockId);
            if (!(arguments instanceof ArgumentMatchers(List<ArgumentMatcher> matchers))) {
                throw new IllegalArgumentException(ERROR_ARGUMENTS_MUST_USE_ARGS);
            }
            registerMock(attributeName, new AttributeMock(mockId, entityMatcher, matchers, false), initialValue);
        }
    }

    /**
     * Emits a new value for a mock to every subscription bound to it.
     *
     * @param mockId the ID of the mock
     * @param value the value to emit
     * @throws IllegalStateException if no mock is registered with the ID
     */
    public void emit(@NonNull String mockId, @NonNull Value value) {
        List<SubscriptionImpl> toFire;
        synchronized (lock) {
            if (!mocksById.containsKey(mockId)) {
                throw new IllegalStateException(ERROR_NO_MOCK_FOR_ID.formatted(mockId));
            }
            currentValueByMockId.put(mockId, value);
            val now = Instant.now();
            for (val entry : keyToMockId.entrySet()) {
                if (entry.getValue().equals(mockId)) {
                    mailbox.put(entry.getKey(), new AttributeBinding(value, now));
                }
            }
            toFire = collectFireable();
        }
        for (val sub : toFire) {
            sub.requestNotification();
        }
    }

    @Override
    public AttributeDependenciesSubscription open(String authorizationSubscriptionId,
            Set<AttributeFinderInvocation> initialAttributeDependencies, AttributeBindingsListener listener) {
        if (authorizationSubscriptionId == null || BlankText.isBlank(authorizationSubscriptionId)) {
            throw new IllegalArgumentException(ERROR_AUTHORIZATION_SUBSCRIPTION_ID_BLANK);
        }
        if (initialAttributeDependencies == null || initialAttributeDependencies.isEmpty()) {
            throw new IllegalArgumentException(ERROR_INITIAL_ATTRIBUTE_DEPENDENCIES_EMPTY);
        }
        SubscriptionImpl sub;
        boolean          fireImmediately;
        synchronized (lock) {
            sub = new SubscriptionImpl(authorizationSubscriptionId, new HashSet<>(initialAttributeDependencies),
                    listener);
            // bindKeys may synchronously fire delegate callbacks that walk subs to find
            // fireable subscriptions. Defer adding this sub to the map so a sync-fire
            // during bindKeys cannot double-fire (once via delegate, once via the
            // explicit fire below).
            bindKeys(initialAttributeDependencies);
            subs.add(sub);
            fireImmediately = sub.allAttributeDependenciesFulfilled();
            if (fireImmediately) {
                sub.gateOpen = true;
            }
        }
        if (fireImmediately) {
            sub.requestNotification();
        }
        return sub;
    }

    @Override
    public void close() {
        synchronized (lock) {
            for (val sub : subs) {
                sub.closed = true;
            }
            subs.clear();
            for (val fwd : forwards.values()) {
                fwd.delegateSub.close();
            }
            forwards.clear();
            mailbox.clear();
            keyToMockId.clear();
            registeredPips.clear();
        }
    }

    /**
     * Checks whether a mock is registered with an ID.
     *
     * @param mockId the ID of the mock
     * @return true if a mock is registered with the ID
     */
    public boolean hasMock(String mockId) {
        synchronized (lock) {
            return mocksById.containsKey(mockId);
        }
    }

    /**
     * Checks whether at least one mock is registered for an attribute.
     *
     * @param attributeName the fully qualified attribute name
     * @return true if a mock is registered for the attribute
     */
    public boolean hasMockForAttribute(String attributeName) {
        synchronized (lock) {
            val list = mocksByName.get(attributeName);
            return list != null && !list.isEmpty();
        }
    }

    /**
     * Removes all mocks and all recorded invocations.
     */
    public void clearAllMocks() {
        synchronized (lock) {
            mocksById.clear();
            mocksByName.clear();
            currentValueByMockId.clear();
            clearInvocations();
        }
    }

    /**
     * Removes all recorded invocations.
     */
    public void clearInvocations() {
        invocations.clear();
        sequenceCounter.set(0);
    }

    /**
     * Returns all recorded invocations.
     *
     * @return the recorded invocations in the order they occurred
     */
    public List<AttributeInvocationRecord> getInvocations() {
        return List.copyOf(invocations);
    }

    /**
     * Returns the recorded invocations of an attribute.
     *
     * @param attributeName the fully qualified attribute name
     * @return the recorded invocations of the attribute in the order they
     * occurred
     */
    public List<AttributeInvocationRecord> getInvocations(String attributeName) {
        return invocations.stream().filter(r -> r.attributeName().equals(attributeName)).toList();
    }

    /**
     * Verifies how often an environment attribute was invoked with matching
     * arguments.
     *
     * @param attributeName the fully qualified attribute name
     * @param arguments the argument matchers created via args()
     * @param times the expected number of invocations
     * @throws IllegalArgumentException if the arguments were not created via
     * args()
     * @throws MockVerificationError if the number of invocations does not match
     */
    public void verifyEnvironmentAttribute(@NonNull String attributeName, @NonNull SaplTestFixture.Parameters arguments,
            @NonNull Times times) {
        if (!(arguments instanceof ArgumentMatchers(List<ArgumentMatcher> matchers))) {
            throw new IllegalArgumentException(ERROR_ARGUMENTS_MUST_USE_ARGS);
        }
        val matched = countMatchingInvocations(attributeName, null, matchers, true);
        if (!times.verify(matched)) {
            throw new MockVerificationError(buildVerificationMessage(attributeName, times, matched),
                    new VerificationFailure(Target.ATTRIBUTE, attributeName, times, matched, null));
        }
    }

    /**
     * Verifies how often an entity attribute was invoked with a matching entity
     * and matching arguments.
     *
     * @param attributeName the fully qualified attribute name
     * @param entityMatcher the matcher for the entity
     * @param arguments the argument matchers created via args()
     * @param times the expected number of invocations
     * @throws IllegalArgumentException if the arguments were not created via
     * args()
     * @throws MockVerificationError if the number of invocations does not match
     */
    public void verifyAttribute(@NonNull String attributeName, @NonNull ArgumentMatcher entityMatcher,
            @NonNull SaplTestFixture.Parameters arguments, @NonNull Times times) {
        if (!(arguments instanceof ArgumentMatchers(List<ArgumentMatcher> matchers))) {
            throw new IllegalArgumentException(ERROR_ARGUMENTS_MUST_USE_ARGS);
        }
        val matched = countMatchingInvocations(attributeName, entityMatcher, matchers, false);
        if (!times.verify(matched)) {
            throw new MockVerificationError(buildVerificationMessage(attributeName, times, matched),
                    new VerificationFailure(Target.ATTRIBUTE, attributeName, times, matched, null));
        }
    }

    /**
     * Verifies that an environment attribute was invoked at least once with
     * matching arguments.
     *
     * @param attributeName the fully qualified attribute name
     * @param arguments the argument matchers created via args()
     * @throws MockVerificationError if the attribute was never invoked
     */
    public void verifyEnvironmentAttributeCalled(@NonNull String attributeName,
            @NonNull SaplTestFixture.Parameters arguments) {
        verifyEnvironmentAttribute(attributeName, arguments, Times.atLeast(1));
    }

    /**
     * Verifies that an entity attribute was invoked at least once with a
     * matching entity and matching arguments.
     *
     * @param attributeName the fully qualified attribute name
     * @param entityMatcher the matcher for the entity
     * @param arguments the argument matchers created via args()
     * @throws MockVerificationError if the attribute was never invoked
     */
    public void verifyAttributeCalled(@NonNull String attributeName, @NonNull ArgumentMatcher entityMatcher,
            @NonNull SaplTestFixture.Parameters arguments) {
        verifyAttribute(attributeName, entityMatcher, arguments, Times.atLeast(1));
    }

    private void validateMockId(String mockId) {
        if (BlankText.isBlank(mockId)) {
            throw new IllegalArgumentException(ERROR_MOCK_ID_BLANK);
        }
        if (mocksById.containsKey(mockId)) {
            throw new IllegalArgumentException(ERROR_MOCK_ID_ALREADY_REGISTERED.formatted(mockId));
        }
    }

    private void registerMock(String attributeName, AttributeMock mock, Value initialValue) {
        mocksByName.computeIfAbsent(attributeName, k -> new ArrayList<>()).add(mock);
        mocksById.put(mock.mockId(), mock);
        if (initialValue != null) {
            currentValueByMockId.put(mock.mockId(), initialValue);
        }
    }

    private boolean bindKeys(Set<AttributeFinderInvocation> keys) {
        val     now         = Instant.now();
        boolean mailboxGrew = false;
        for (val key : keys) {
            mailboxGrew |= bindKey(key, now);
        }
        return mailboxGrew;
    }

    private boolean bindKey(AttributeFinderInvocation key, Instant now) {
        if (keyToMockId.containsKey(key)) {
            // Mock-bound: shared across consumers, no refcount needed (mocks live for the
            // broker lifetime).
            return false;
        }
        val existingForward = forwards.get(key);
        if (existingForward != null) {
            existingForward.refcount++;
            return false;
        }
        val match = findMostSpecificMatch(key);
        recordInvocation(key);
        if (match.isPresent()) {
            return seedFromMockMatch(key, match.get().mockId(), now);
        }
        if (registeredPips.containsKey(key.attributeName().full())) {
            return seedFromRegisteredPip(key, now);
        }
        if (delegate != null) {
            openDelegateForward(key);
            return false;
        }
        return seedAsUndefined(key, now);
    }

    private boolean seedFromMockMatch(AttributeFinderInvocation key, String mockId, Instant now) {
        keyToMockId.put(key, mockId);
        val current = currentValueByMockId.get(mockId);
        if (current == null || mailbox.containsKey(key)) {
            return false;
        }
        mailbox.put(key, new AttributeBinding(current, now));
        return true;
    }

    private boolean seedFromRegisteredPip(AttributeFinderInvocation key, Instant now) {
        val initial = registeredPips.get(key.attributeName().full());
        if (initial == null || mailbox.containsKey(key)) {
            return false;
        }
        mailbox.put(key, new AttributeBinding(initial, now));
        return true;
    }

    private boolean seedAsUndefined(AttributeFinderInvocation key, Instant now) {
        if (mailbox.containsKey(key)) {
            return false;
        }
        mailbox.put(key, new AttributeBinding(Value.UNDEFINED, now));
        return true;
    }

    private void openDelegateForward(AttributeFinderInvocation key) {
        val singleKeyAttributeDependencies = Set.of(key);
        val forwardId                      = "mock-broker-forward-" + UUID.randomUUID();
        val delegateSub                    = delegate.open(forwardId, singleKeyAttributeDependencies, snap -> {
                                               onDelegateForwardUpdate(key, snap);
                                               return singleKeyAttributeDependencies;
                                           });
        forwards.put(key, new ForwardEntry(delegateSub, 1));
    }

    private void onDelegateForwardUpdate(AttributeFinderInvocation key,
            Map<AttributeFinderInvocation, AttributeBinding> snap) {
        List<SubscriptionImpl> toFire;
        synchronized (lock) {
            val incoming = snap.get(key);
            if (incoming != null) {
                mailbox.put(key, incoming);
            }
            toFire = collectFireableForKey(key);
        }
        for (val sub : toFire) {
            sub.requestNotification();
        }
    }

    private List<SubscriptionImpl> collectFireableForKey(AttributeFinderInvocation key) {
        val toFire = new ArrayList<SubscriptionImpl>();
        for (val sub : subs) {
            if (sub.closed || !sub.attributeDependencies.contains(key)) {
                continue;
            }
            if (!sub.gateOpen && sub.allAttributeDependenciesFulfilled()) {
                sub.gateOpen = true;
                toFire.add(sub);
            } else if (sub.gateOpen) {
                toFire.add(sub);
            }
        }
        return toFire;
    }

    private Optional<AttributeMock> findMostSpecificMatch(AttributeFinderInvocation invocation) {
        val attributeMocks = mocksByName.get(invocation.attributeName().full());
        if (attributeMocks == null || attributeMocks.isEmpty()) {
            return Optional.empty();
        }
        val isEnv = invocation.isEnvironmentAttributeInvocation();
        return attributeMocks.stream().filter(m -> m.isEnvironmentAttribute() == isEnv)
                .filter(m -> m.matches(invocation.entity(), invocation.arguments()))
                .max(Comparator.comparingInt(AttributeMock::specificity));
    }

    private void recordInvocation(AttributeFinderInvocation invocation) {
        invocations.add(new AttributeInvocationRecord(invocation.attributeName().full(), invocation.entity(),
                invocation.arguments(), sequenceCounter.getAndIncrement()));
    }

    private List<SubscriptionImpl> collectFireable() {
        val toFire = new ArrayList<SubscriptionImpl>();
        for (val sub : subs) {
            if (sub.closed) {
                continue;
            }
            if (!sub.gateOpen && sub.allAttributeDependenciesFulfilled()) {
                sub.gateOpen = true;
                toFire.add(sub);
            } else if (sub.gateOpen) {
                toFire.add(sub);
            }
        }
        return toFire;
    }

    private int countMatchingInvocations(String name, ArgumentMatcher entityMatcher, List<ArgumentMatcher> argMatchers,
            boolean isEnvironment) {
        return (int) invocations.stream().filter(r -> r.attributeName().equals(name))
                .filter(r -> isEnvironment == r.isEnvironmentAttribute())
                .filter(r -> isEnvironment || entityMatcher == null || entityMatcher.matches(r.entity()))
                .filter(r -> argumentsMatch(r.arguments(), argMatchers)).count();
    }

    private boolean argumentsMatch(List<Value> arguments, List<ArgumentMatcher> matchers) {
        if (arguments.size() != matchers.size()) {
            return false;
        }
        for (int i = 0; i < arguments.size(); i++) {
            if (!matchers.get(i).matches(arguments.get(i))) {
                return false;
            }
        }
        return true;
    }

    private String buildVerificationMessage(String attributeName, Times times, int actualCount) {
        val sb = new StringBuilder();
        sb.append(ERROR_VERIFICATION_FAILED.formatted(attributeName));
        sb.append(times.failureMessage(actualCount));
        val attributeInvocations = getInvocations(attributeName);
        if (attributeInvocations.isEmpty()) {
            sb.append(ERROR_VERIFICATION_NO_INVOCATIONS.formatted(attributeName));
        } else {
            sb.append(ERROR_VERIFICATION_RECORDED.formatted(attributeName));
            for (val inv : attributeInvocations) {
                sb.append("\n  - ").append(inv);
            }
        }
        return sb.toString();
    }

    private static final class ForwardEntry {
        final AttributeDependenciesSubscription delegateSub;
        int                                     refcount;

        ForwardEntry(AttributeDependenciesSubscription delegateSub, int refcount) {
            this.delegateSub = delegateSub;
            this.refcount    = refcount;
        }
    }

    private record AttributeMock(
            String mockId,
            ArgumentMatcher entityMatcher,
            List<ArgumentMatcher> argumentMatchers,
            boolean isEnvironmentAttribute) {

        AttributeMock {
            argumentMatchers = List.copyOf(argumentMatchers);
        }

        boolean matches(Value entity, List<Value> arguments) {
            if (arguments.size() != argumentMatchers.size()) {
                return false;
            }
            if (!isEnvironmentAttribute && entityMatcher != null && !entityMatcher.matches(entity)) {
                return false;
            }
            for (int i = 0; i < arguments.size(); i++) {
                if (!argumentMatchers.get(i).matches(arguments.get(i))) {
                    return false;
                }
            }
            return true;
        }

        int specificity() {
            int entitySpecificity = (entityMatcher != null) ? entityMatcher.specificity() : 0;
            int argsSpecificity   = argumentMatchers.stream().mapToInt(ArgumentMatcher::specificity).sum();
            return entitySpecificity + argsSpecificity;
        }
    }

    private final class SubscriptionImpl implements AttributeDependenciesSubscription {
        final String                    id;
        final AttributeBindingsListener listener;
        Set<AttributeFinderInvocation>  attributeDependencies;
        boolean                         gateOpen;
        boolean                         closed;

        SubscriptionImpl(String id,
                Set<AttributeFinderInvocation> attributeDependencies,
                AttributeBindingsListener listener) {
            this.id                    = id;
            this.attributeDependencies = attributeDependencies;
            this.listener              = listener;
        }

        @Override
        public void close() {
            synchronized (lock) {
                closed = true;
                subs.remove(this);
                releaseKeys(attributeDependencies);
                // Note: keyToMockId entries kept in case other subs share the key.
                // Mocks live for the broker lifetime. Only delegate forwards are refcounted.
            }
        }

        boolean allAttributeDependenciesFulfilled() {
            for (val key : attributeDependencies) {
                if (!mailbox.containsKey(key)) {
                    return false;
                }
            }
            return true;
        }

        Map<AttributeFinderInvocation, AttributeBinding> currentSnapshot() {
            val result = HashMap.<AttributeFinderInvocation, AttributeBinding>newHashMap(attributeDependencies.size());
            for (val key : attributeDependencies) {
                val v = mailbox.get(key);
                if (v != null) {
                    result.put(key, v);
                }
            }
            return Map.copyOf(result);
        }

        void requestNotification() {
            Map<AttributeFinderInvocation, AttributeBinding> snapshot;
            AttributeBindingsListener                        cb;
            synchronized (lock) {
                if (closed) {
                    return;
                }
                snapshot = currentSnapshot();
                cb       = listener;
            }
            val newAttributeDependencies = cb.onAttributeBindings(snapshot);
            if (newAttributeDependencies == null || newAttributeDependencies.isEmpty()) {
                throw new IllegalStateException(ERROR_RETURNED_ATTRIBUTE_DEPENDENCIES_EMPTY.formatted(id));
            }
            boolean refire;
            synchronized (lock) {
                if (closed) {
                    return;
                }
                if (newAttributeDependencies.equals(attributeDependencies)) {
                    refire = false;
                } else {
                    val added = new HashSet<>(newAttributeDependencies);
                    added.removeAll(attributeDependencies);
                    val removed = new HashSet<>(attributeDependencies);
                    removed.removeAll(newAttributeDependencies);
                    bindKeys(added);
                    releaseKeys(removed);
                    attributeDependencies = new HashSet<>(newAttributeDependencies);
                    val nowFulfilled    = allAttributeDependenciesFulfilled();
                    val addedHasMailbox = added.stream().anyMatch(mailbox::containsKey);
                    refire   = addedHasMailbox && nowFulfilled;
                    gateOpen = nowFulfilled;
                }
            }
            if (refire) {
                requestNotification();
            }
        }

        private void releaseKeys(Set<AttributeFinderInvocation> keys) {
            for (val key : keys) {
                val fwd = forwards.get(key);
                if (fwd == null) {
                    continue;
                }
                fwd.refcount--;
                if (fwd.refcount == 0) {
                    fwd.delegateSub.close();
                    forwards.remove(key);
                    mailbox.remove(key);
                }
            }
        }
    }
}
