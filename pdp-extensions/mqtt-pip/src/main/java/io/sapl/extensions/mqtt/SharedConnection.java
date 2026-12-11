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
package io.sapl.extensions.mqtt;

import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttTopic;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;
import com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient;
import com.hivemq.client.mqtt.mqtt5.Mqtt5ClientBuilder;
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5SubAckException;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Cancellable;
import io.sapl.api.stream.TimeScheduler;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A connection to an MQTT broker that the streams with equal connection
 * settings share. It belongs to no stream. It connects when the first stream
 * joins, subscribes for every stream, hands each message to the streams whose
 * topic filters match, subscribes again after a loss, gives a topic filter back
 * when the last stream that holds it is gone, and disconnects when the last
 * stream is gone.
 * <p>
 * Every change of the connection and its subscriptions is a step, and the steps
 * run one after the other. The MQTT broker is asked one request at a time. So
 * the subscriptions of streams never race, and no thread waits for an answer.
 */
@Slf4j
final class SharedConnection {

    /**
     * How long the first connection may take before the streams on it fail.
     */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10L);
    /**
     * How long the MQTT broker may take to acknowledge a subscription or an
     * unsubscription.
     */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5L);

    static final String ERROR_CONNECT_TIMED_OUT      = "The MQTT broker did not accept the connection within %d seconds.";
    static final String ERROR_MQTT_CONNECT_FAILED    = "Failed to connect or subscribe to MQTT broker: %s";
    static final String ERROR_MQTT_MESSAGE_UNDECODED = "Failed to decode a message of the MQTT broker: %s";
    static final String ERROR_SUBSCRIPTION_REFUSED   = "The MQTT broker refused the subscription to the topic filter '%s': %s";
    static final String ERROR_SUBSCRIPTION_TIMED_OUT = "The MQTT broker did not acknowledge the subscription to the topic filter '%s' within %d seconds.";

    private static final String MULTI_LEVEL_WILDCARD  = "#";
    private static final String RESERVED_TOPIC_PREFIX = "$";
    private static final String SINGLE_LEVEL_WILDCARD = "+";

    /** The network side of the connection. */
    private enum Link {
        /** No attempt to connect was started yet. */
        UNOPENED,
        /** The MQTT broker has not accepted the first attempt yet. */
        CONNECTING,
        /** The MQTT broker accepted the connection. */
        CONNECTED,
        /** The connection is lost and the MQTT client connects again. */
        LOST
    }

    /** How far a subscription is on the connection that is open now. */
    private enum Progress {
        /** Not sent. */
        WAITING,
        /** Sent, not acknowledged. */
        SENT,
        /** Acknowledged. */
        SUBSCRIBED
    }

    /** One topic filter of one stream and how far its subscription is. */
    private static final class Entry {

        private final ConnectionMember member;
        private final MqttTopicFilter  filter;
        // Whether the first level of the topic filter is a wildcard. MQTT matches
        // such a topic filter with no topic that begins with $.
        private final boolean beginsWithWildcard;
        private Progress      progress = Progress.WAITING;
        // Whether the MQTT broker acknowledged the subscription at least once, on
        // this connection or on one before a loss.
        private boolean joined;
        // The deadline the acknowledgement is awaited by, or null without one.
        private Object      awaited;
        private Cancellable deadline = Cancellable.NOOP;

        private Entry(ConnectionMember member, MqttTopicFilter filter) {
            this.member = member;
            this.filter = filter;
            val firstLevel = filter.getLevels().get(0);
            this.beginsWithWildcard = SINGLE_LEVEL_WILDCARD.equals(firstLevel)
                    || MULTI_LEVEL_WILDCARD.equals(firstLevel);
        }

        private boolean matches(MqttTopic topic) {
            if (beginsWithWildcard && topic.toString().startsWith(RESERVED_TOPIC_PREFIX)) {
                return false;
            }
            return filter.matches(topic);
        }

        private void clearDeadline() {
            awaited = null;
            deadline.cancel();
            deadline = Cancellable.NOOP;
        }
    }

    /** The one request the MQTT broker has not answered yet. */
    private static final class Request {

        // The entry of a subscription, or null for an unsubscription.
        private final Entry subscription;
        private Cancellable deadline = Cancellable.NOOP;

        private Request(Entry subscription) {
            this.subscription = subscription;
        }
    }

    private final ConnectionSettings                                  settings;
    private final String                                              clientId;
    private final Mqtt5AsyncClient                                    client;
    private final Function<Mqtt5Publish, Value>                       decode;
    private final ConcurrentMap<ConnectionSettings, SharedConnection> registry;
    private final Clock                                               clock;
    private final TimeScheduler                                       scheduler;

    private final Queue<Runnable> steps        = new ConcurrentLinkedQueue<>();
    private final AtomicInteger   stepsWaiting = new AtomicInteger();

    // The streams on the connection in the order they joined, and whether no
    // stream joins any more.
    private final ReentrantLock          membersLock = new ReentrantLock();
    private final List<ConnectionMember> members     = new ArrayList<>();
    private boolean                      closed;

    // Everything below is read and written by the steps only.
    private final List<Entry>            entries         = new ArrayList<>();
    private final Set<ConnectionMember>  followed        = new HashSet<>();
    private final Deque<MqttTopicFilter> unsubscribes    = new ArrayDeque<>();
    private Link                         link            = Link.UNOPENED;
    private boolean                      established;
    private Instant                      turnSince;
    private Cancellable                  connectDeadline = Cancellable.NOOP;
    private Request                      outstanding;
    private String                       lastFailure;

    // Written by the steps and read by the threads of the MQTT client as well.
    private volatile List<Entry> routes = List.of();
    private volatile boolean     finished;

    /**
     * @param settings the settings the connection is shared by
     * @param clientId the client identifier
     * @param clientBuilder builds the MQTT client with its address, transport,
     * credentials and automatic reconnect
     * @param decode gives the value of a message
     * @param registry the shared connections by their settings, which the
     * connection leaves when it ends
     * @param clock tells the time
     * @param scheduler runs the timers
     */
    SharedConnection(ConnectionSettings settings,
            String clientId,
            Mqtt5ClientBuilder clientBuilder,
            Function<Mqtt5Publish, Value> decode,
            ConcurrentMap<ConnectionSettings, SharedConnection> registry,
            Clock clock,
            TimeScheduler scheduler) {
        this.settings  = settings;
        this.clientId  = clientId;
        this.decode    = decode;
        this.registry  = registry;
        this.clock     = clock;
        this.scheduler = scheduler;
        this.turnSince = clock.instant();
        // The listeners come after the one of the automatic reconnect, so that what
        // they tell the reconnector is what counts.
        this.client = clientBuilder.addConnectedListener(context -> tell(this::onConnected))
                .addDisconnectedListener(this::onDisconnected).buildAsync();
    }

    /**
     * Puts a stream on the connection.
     *
     * @param member the stream
     * @return whether the connection took the stream. A connection that has ended
     * takes none.
     */
    boolean admit(ConnectionMember member) {
        membersLock.lock();
        try {
            if (closed) {
                return false;
            }
            members.add(member);
            return true;
        } finally {
            membersLock.unlock();
        }
    }

    /** Lets the connection act on the streams that joined. */
    void membersChanged() {
        tell(this::advance);
    }

    /**
     * Takes a stream off the connection and ends it.
     *
     * @param member the stream
     */
    void leave(ConnectionMember member) {
        member.end();
        remove(member);
        tell(this::advance);
    }

    /**
     * Ends the connection without ending its streams.
     *
     * @return completes when the MQTT broker has taken the disconnect, or at once
     * without an accepted connection
     */
    CompletableFuture<Void> shutDown() {
        val disconnected = new CompletableFuture<Void>();
        tell(() -> {
            if (finished) {
                disconnected.complete(null);
            } else {
                takeMembers();
                release().whenComplete((done, failure) -> disconnected.complete(null));
            }
        });
        return disconnected;
    }

    // Runs the steps one after the other. A thread that finds a step running
    // leaves its own to the thread that runs it.
    private void tell(Runnable step) {
        steps.add(step);
        if (stepsWaiting.getAndIncrement() != 0) {
            return;
        }
        do {
            run(steps.poll());
        } while (stepsWaiting.decrementAndGet() != 0);
    }

    private void run(Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            failAll(ERROR_MQTT_CONNECT_FAILED.formatted(messageOf(e)));
        }
    }

    private void advance() {
        if (finished) {
            return;
        }
        follow();
        if (entries.isEmpty() && hasNothingToGiveBack()) {
            // A stream that joins in this moment makes the next step.
            closeIfUnused();
            return;
        }
        proceed();
    }

    // Takes over who joined and who left since the last step. New streams get an
    // entry for each of their topic filters, and the topic filters only streams
    // that left held are to be unsubscribed.
    private void follow() {
        val present = presentMembers();
        val givenUp = removeEntriesOfStreamsThatLeft(present);
        followed.retainAll(present);
        if (outstanding != null && outstanding.subscription != null
                && !present.contains(outstanding.subscription.member)) {
            // The acknowledgement of a subscription no stream waits for is not waited
            // for.
            forgetOutstanding();
        }
        for (val filter : givenUp) {
            if (!isHeld(filter) && !unsubscribes.contains(filter)) {
                unsubscribes.add(filter);
            }
        }
        addEntriesOfStreamsThatJoined(present);
        routes = List.copyOf(entries);
    }

    // Returns the topic filters the removed entries were subscribed with or were
    // being subscribed with. The turn passes on if an entry goes whose
    // subscription the MQTT broker never acknowledged.
    private Set<MqttTopicFilter> removeEntriesOfStreamsThatLeft(Set<ConnectionMember> present) {
        val givenUp    = new LinkedHashSet<MqttTopicFilter>();
        var turnPasses = false;
        val remaining  = entries.iterator();
        while (remaining.hasNext()) {
            val entry = remaining.next();
            if (!present.contains(entry.member)) {
                remaining.remove();
                entry.clearDeadline();
                turnPasses |= !entry.joined;
                if (entry.progress != Progress.WAITING) {
                    givenUp.add(entry.filter);
                }
            }
        }
        if (turnPasses) {
            turnSince = clock.instant();
        }
        return givenUp;
    }

    private void addEntriesOfStreamsThatJoined(Set<ConnectionMember> present) {
        for (val member : present) {
            if (followed.add(member)) {
                for (val filter : member.filters()) {
                    entries.add(new Entry(member, filter));
                }
            }
        }
    }

    private Set<ConnectionMember> presentMembers() {
        membersLock.lock();
        try {
            return new LinkedHashSet<>(members);
        } finally {
            membersLock.unlock();
        }
    }

    private boolean isHeld(MqttTopicFilter filter) {
        for (val entry : entries) {
            if (entry.filter.equals(filter)) {
                return true;
            }
        }
        return false;
    }

    // Whether the MQTT broker holds no subscription that is still to be given
    // back.
    private boolean hasNothingToGiveBack() {
        return link != Link.CONNECTED || (unsubscribes.isEmpty() && outstanding == null);
    }

    // Does what can be done without waiting: starts the first attempt to connect
    // and sends the next request.
    private void proceed() {
        if (link == Link.UNOPENED) {
            connect();
        }
        if (!established) {
            return;
        }
        expectNextNewSubscription();
        if (link != Link.CONNECTED || outstanding != null) {
            return;
        }
        val givenBack = unsubscribes.poll();
        if (givenBack != null) {
            unsubscribe(givenBack);
            return;
        }
        for (val entry : entries) {
            if (entry.progress == Progress.WAITING) {
                subscribe(entry);
                return;
            }
        }
    }

    private void connect() {
        link            = Link.CONNECTING;
        connectDeadline = scheduler.scheduleAt(clock.instant().plus(CONNECT_TIMEOUT),
                () -> tell(this::onConnectDeadline));
        client.connectWith().restrictions().maximumPacketSize(settings.maximumPacketSizeBytes()).applyRestrictions()
                .send().whenComplete((accepted, failure) -> {
                    if (failure != null) {
                        tell(() -> onConnectGivenUp(failure));
                    }
                });
    }

    // The streams that never were subscribed wait one after the other, each from
    // the moment its turn has come, also while the connection is lost.
    private void expectNextNewSubscription() {
        for (val entry : entries) {
            if (!entry.joined) {
                if (entry.awaited == null) {
                    expect(entry, later(entry.member.joinedAt(), turnSince).plus(REQUEST_TIMEOUT));
                }
                return;
            }
        }
    }

    private void expect(Entry entry, Instant when) {
        val awaited = new Object();
        entry.awaited  = awaited;
        entry.deadline = scheduler.scheduleAt(when, () -> tell(() -> onSubscriptionDeadline(entry, awaited)));
    }

    private void subscribe(Entry entry) {
        entry.progress = Progress.SENT;
        if (entry.awaited == null) {
            expect(entry, clock.instant().plus(REQUEST_TIMEOUT));
        }
        send(new Request(entry), () -> client.subscribeWith().topicFilter(entry.filter).qos(entry.member.qos()).send());
    }

    private void unsubscribe(MqttTopicFilter filter) {
        val request = new Request(null);
        request.deadline = scheduler.scheduleAt(clock.instant().plus(REQUEST_TIMEOUT),
                () -> tell(() -> onUnsubscriptionDeadline(request)));
        send(request, () -> client.unsubscribeWith().addTopicFilter(filter).send());
    }

    private void send(Request request, Supplier<CompletableFuture<?>> sending) {
        outstanding = request;
        try {
            sending.get().whenComplete((answer, failure) -> tell(() -> onAnswered(request, failure)));
        } catch (RuntimeException e) {
            tell(() -> onAnswered(request, e));
        }
    }

    private void forgetOutstanding() {
        if (outstanding != null) {
            outstanding.deadline.cancel();
            outstanding = null;
        }
    }

    private void onConnected() {
        if (finished) {
            // The MQTT broker accepted a connection no stream waits for any more.
            disconnect();
            return;
        }
        link = Link.CONNECTED;
        if (!established) {
            established = true;
            turnSince   = clock.instant();
            connectDeadline.cancel();
        }
        lastFailure = null;
        // The MQTT client forgets who takes its messages with every connection that
        // ends.
        client.publishes(MqttGlobalPublishFilter.ALL, this::route);
        advance();
    }

    // Runs on the thread of the MQTT client, which asks here whether and how it
    // connects again.
    private void onDisconnected(MqttClientDisconnectedContext context) {
        val reconnector = context.getReconnector();
        // The subscriptions are made again here, so that a subscription the MQTT
        // broker refuses or does not acknowledge then ends its stream.
        reconnector.resubscribeIfSessionExpired(false);
        if (finished) {
            reconnector.reconnect(false);
        }
        val reason = messageOf(context.getCause());
        tell(() -> onLost(reason));
    }

    // The connection is lost or an attempt to connect failed. Every subscription
    // is to be made again on the next connection.
    private void onLost(String reason) {
        log.debug("The connection of the MQTT client '{}' failed: {}", clientId, reason);
        if (finished) {
            return;
        }
        link        = Link.LOST;
        lastFailure = reason;
        forgetOutstanding();
        unsubscribes.clear();
        val told = new HashSet<ConnectionMember>();
        for (val entry : entries) {
            entry.progress = Progress.WAITING;
            if (entry.joined) {
                entry.clearDeadline();
            }
            if (entry.member.emitAtRetry() && told.add(entry.member)) {
                entry.member.tellLostConnection();
            }
        }
        advance();
    }

    private void onConnectDeadline() {
        if (finished || established) {
            return;
        }
        if (lastFailure == null) {
            failAll(ERROR_CONNECT_TIMED_OUT.formatted(CONNECT_TIMEOUT.toSeconds()));
        } else {
            failAll(ERROR_MQTT_CONNECT_FAILED.formatted(lastFailure));
        }
    }

    private void onConnectGivenUp(Throwable failure) {
        if (!finished) {
            failAll(ERROR_MQTT_CONNECT_FAILED.formatted(messageOf(causeOf(failure))));
        }
    }

    private void onAnswered(Request request, Throwable failure) {
        if (outstanding != request) {
            return;
        }
        forgetOutstanding();
        if (request.subscription != null) {
            onSubscriptionAnswered(request.subscription, failure);
        } else if (failure != null) {
            log.debug("The MQTT broker did not take an unsubscription of the MQTT client '{}': {}", clientId,
                    messageOf(causeOf(failure)));
        }
        advance();
    }

    private void onSubscriptionAnswered(Entry entry, Throwable failure) {
        if (failure == null) {
            entry.progress = Progress.SUBSCRIBED;
            entry.clearDeadline();
            if (!entry.joined) {
                entry.joined = true;
                turnSince    = clock.instant();
            }
            return;
        }
        // The MQTT broker holds no subscription that would be to give back.
        entry.progress = Progress.WAITING;
        if (causeOf(failure) instanceof Mqtt5SubAckException refusal) {
            fail(entry.member, ERROR_SUBSCRIPTION_REFUSED.formatted(entry.filter, reasonOf(refusal)));
        } else {
            fail(entry.member, ERROR_MQTT_CONNECT_FAILED.formatted(messageOf(causeOf(failure))));
        }
    }

    private void onSubscriptionDeadline(Entry entry, Object awaited) {
        if (entry.awaited != awaited) {
            return;
        }
        // Following the streams gives back a subscription that was sent.
        fail(entry.member, ERROR_SUBSCRIPTION_TIMED_OUT.formatted(entry.filter, REQUEST_TIMEOUT.toSeconds()));
        advance();
    }

    private void onUnsubscriptionDeadline(Request request) {
        if (outstanding != request) {
            return;
        }
        log.debug("The MQTT broker did not acknowledge an unsubscription of the MQTT client '{}' in time.", clientId);
        forgetOutstanding();
        advance();
    }

    // Hands a message to every stream once for each of its topic filters the
    // topic matches. Runs on a thread of the MQTT client.
    private void route(Mqtt5Publish publish) {
        try {
            Value message = null;
            for (val entry : routes) {
                if (entry.matches(publish.getTopic())) {
                    if (message == null) {
                        message = decode.apply(publish);
                    }
                    entry.member.deliver(message);
                }
            }
        } catch (RuntimeException e) {
            // The MQTT client hands out no further message after a failure here.
            tell(() -> failAll(ERROR_MQTT_MESSAGE_UNDECODED.formatted(messageOf(e))));
        }
    }

    // Ends one stream with an error. Its entries go when the streams are
    // followed next.
    private void fail(ConnectionMember member, String message) {
        remove(member);
        member.fail(message);
    }

    // Ends every stream with an error and the connection with them.
    private void failAll(String message) {
        if (finished) {
            return;
        }
        val failed = takeMembers();
        release();
        for (val member : failed) {
            member.fail(message);
        }
    }

    // Closes the connection for new streams and ends it, unless a stream joined
    // in the meantime.
    private void closeIfUnused() {
        membersLock.lock();
        try {
            if (!members.isEmpty()) {
                return;
            }
            closed = true;
        } finally {
            membersLock.unlock();
        }
        release();
    }

    private void remove(ConnectionMember member) {
        membersLock.lock();
        try {
            members.remove(member);
        } finally {
            membersLock.unlock();
        }
    }

    // Closes the connection for new streams and takes the ones on it.
    private List<ConnectionMember> takeMembers() {
        membersLock.lock();
        try {
            closed = true;
            val taken = List.copyOf(members);
            members.clear();
            return taken;
        } finally {
            membersLock.unlock();
        }
    }

    // Ends the connection: no timer, no entry and no place among the shared
    // connections is left, and an accepted connection is disconnected.
    private CompletableFuture<Void> release() {
        finished = true;
        registry.remove(settings, this);
        connectDeadline.cancel();
        forgetOutstanding();
        for (val entry : entries) {
            entry.clearDeadline();
        }
        entries.clear();
        followed.clear();
        unsubscribes.clear();
        routes = List.of();
        if (link == Link.CONNECTED) {
            return disconnect();
        }
        return CompletableFuture.completedFuture(null);
    }

    // Completes when the MQTT broker has taken the disconnect or the disconnect
    // failed.
    private CompletableFuture<Void> disconnect() {
        try {
            return client.disconnect().handle((done, failure) -> {
                if (failure != null) {
                    log.debug("Disconnect failed for client {}: {}", clientId, messageOf(causeOf(failure)));
                }
                return null;
            });
        } catch (RuntimeException e) {
            log.debug("Disconnect failed for client {}: {}", clientId, messageOf(e));
            return CompletableFuture.completedFuture(null);
        }
    }

    private static Instant later(Instant one, Instant other) {
        if (one.isAfter(other)) {
            return one;
        }
        return other;
    }

    private static String reasonOf(Mqtt5SubAckException refusal) {
        val reasonCodes = refusal.getMqttMessage().getReasonCodes();
        if (reasonCodes.isEmpty()) {
            return messageOf(refusal);
        }
        return reasonCodes.get(0).name();
    }

    private static Throwable causeOf(Throwable failure) {
        if (failure instanceof CompletionException && failure.getCause() != null) {
            return failure.getCause();
        }
        return failure;
    }

    static String messageOf(Throwable failure) {
        if (failure.getMessage() == null) {
            return failure.toString();
        }
        return failure.getMessage();
    }
}
