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

import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Cancellable;
import io.sapl.api.stream.TimeScheduler;
import lombok.val;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

/**
 * One stream on a shared connection to an MQTT broker: what it subscribes to
 * and where its values go. Nothing reaches the stream after it has ended.
 */
final class ConnectionMember {

    private final List<MqttTopicFilter> filters;
    private final MqttQos               qos;
    private final boolean               emitAtRetry;
    private final Instant               joinedAt;
    private final Consumer<Value>       emit;
    private final Runnable              complete;

    // Guards what follows, so that nothing is emitted after the last value of
    // the stream.
    private final ReentrantLock lock                 = new ReentrantLock();
    private Cancellable         defaultResponseTimer = Cancellable.NOOP;
    private boolean             answered;
    private boolean             ended;

    /**
     * @param filters the topic filters of the stream, one for each time a topic
     * is named
     * @param qos the quality of service level of its subscriptions
     * @param emitAtRetry whether the stream is told a lost connection
     * @param joinedAt when the stream was opened
     * @param emit takes the values of the stream
     * @param complete ends the stream
     */
    ConnectionMember(List<MqttTopicFilter> filters,
            MqttQos qos,
            boolean emitAtRetry,
            Instant joinedAt,
            Consumer<Value> emit,
            Runnable complete) {
        this.filters     = List.copyOf(filters);
        this.qos         = qos;
        this.emitAtRetry = emitAtRetry;
        this.joinedAt    = joinedAt;
        this.emit        = emit;
        this.complete    = complete;
    }

    /**
     * @return the topic filters of the stream, one for each time a topic is named
     */
    List<MqttTopicFilter> filters() {
        return filters;
    }

    /**
     * @return the quality of service level of its subscriptions
     */
    MqttQos qos() {
        return qos;
    }

    /**
     * @return whether the stream is told a lost connection
     */
    boolean emitAtRetry() {
        return emitAtRetry;
    }

    /**
     * @return when the stream was opened
     */
    Instant joinedAt() {
        return joinedAt;
    }

    /**
     * Gives the stream a value at a time if no message has reached it by then.
     *
     * @param when the time
     * @param defaultResponse the value
     * @param scheduler runs the timer
     */
    void answerWithoutMessageAt(Instant when, Value defaultResponse, TimeScheduler scheduler) {
        val timer = scheduler.scheduleAt(when, () -> answerWithoutMessage(defaultResponse));
        lock.lock();
        try {
            if (ended) {
                timer.cancel();
            } else {
                defaultResponseTimer = timer;
            }
        } finally {
            lock.unlock();
        }
    }

    private void answerWithoutMessage(Value defaultResponse) {
        lock.lock();
        try {
            if (!ended && !answered) {
                answered = true;
                emit.accept(defaultResponse);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Gives the stream the value of a message.
     *
     * @param message the value
     */
    void deliver(Value message) {
        lock.lock();
        try {
            if (!ended) {
                answered = true;
                emit.accept(message);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Tells the stream that its connection is lost. */
    void tellLostConnection() {
        lock.lock();
        try {
            if (!ended) {
                emit.accept(Value.UNDEFINED);
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Ends the stream with an error.
     *
     * @param message the message of the error
     */
    void fail(String message) {
        lock.lock();
        try {
            if (end()) {
                emit.accept(Value.error(message));
                complete.run();
            }
        } finally {
            lock.unlock();
        }
    }

    /**
     * Ends the stream for the connection: nothing reaches it any more and its
     * timer is cancelled.
     *
     * @return whether the stream had not ended before
     */
    boolean end() {
        lock.lock();
        try {
            if (ended) {
                return false;
            }
            ended = true;
            defaultResponseTimer.cancel();
            return true;
        } finally {
            lock.unlock();
        }
    }
}
