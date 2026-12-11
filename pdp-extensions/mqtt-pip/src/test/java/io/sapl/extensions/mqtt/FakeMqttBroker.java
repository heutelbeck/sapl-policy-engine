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

import com.hivemq.client.mqtt.datatypes.MqttTopic;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;
import lombok.val;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An MQTT 5 broker for tests on a loopback socket. It answers CONNECT,
 * SUBSCRIBE, UNSUBSCRIBE and PINGREQ, records what its clients send, and lets a
 * test hold back or refuse an acknowledgement, publish a message and cut its
 * connections. It speaks only the part of MQTT 5 the tests need.
 */
final class FakeMqttBroker implements AutoCloseable {

    /**
     * The reason code of a connection or a subscription the MQTT broker does not
     * authorize.
     */
    static final int NOT_AUTHORIZED = 0x87;

    private static final int TYPE_CONNECT     = 1;
    private static final int TYPE_SUBSCRIBE   = 8;
    private static final int TYPE_UNSUBSCRIBE = 10;
    private static final int TYPE_PINGREQ     = 12;
    private static final int TYPE_DISCONNECT  = 14;

    private static final int HEADER_CONNACK  = 0x20;
    private static final int HEADER_PUBLISH  = 0x30;
    private static final int HEADER_SUBACK   = 0x90;
    private static final int HEADER_UNSUBACK = 0xB0;
    private static final int HEADER_PINGRESP = 0xD0;

    private static final int PROPERTY_PAYLOAD_FORMAT_INDICATOR     = 0x01;
    private static final int PROPERTY_CONTENT_TYPE                 = 0x03;
    private static final int PROPERTY_ASSIGNED_CLIENT_IDENTIFIER   = 0x12;
    private static final int PROPERTY_SESSION_EXPIRY_INTERVAL      = 0x11;
    private static final int PROPERTY_REQUEST_PROBLEM_INFORMATION  = 0x17;
    private static final int PROPERTY_REASON_STRING                = 0x1F;
    private static final int PROPERTY_REQUEST_RESPONSE_INFORMATION = 0x19;
    private static final int PROPERTY_RECEIVE_MAXIMUM              = 0x21;
    private static final int PROPERTY_TOPIC_ALIAS_MAXIMUM          = 0x22;
    private static final int PROPERTY_MAXIMUM_PACKET_SIZE          = 0x27;

    private static final int FLAG_USERNAME = 0x80;
    private static final int FLAG_PASSWORD = 0x40;
    private static final int FLAG_WILL     = 0x04;

    /** What a client sent. */
    sealed interface Received permits Connect, Subscribe, Unsubscribe, Disconnect {
        /**
         * @return the number of the connection the packet came on, counted from 1 in
         * the order the connections were accepted
         */
        int connection();
    }

    /**
     * A CONNECT.
     *
     * @param connection the number of the connection
     * @param clientId the client identifier
     * @param username the user name, or null without one
     * @param password the password, or null without one
     * @param maximumPacketSize the Maximum Packet Size the client announces, or
     * null without the property
     */
    record Connect(int connection, String clientId, String username, String password, Long maximumPacketSize)
            implements Received {}

    /**
     * One topic filter of a SUBSCRIBE.
     *
     * @param connection the number of the connection
     * @param filter the topic filter
     * @param qos the requested quality of service level
     */
    record Subscribe(int connection, String filter, int qos) implements Received {}

    /**
     * One topic filter of an UNSUBSCRIBE.
     *
     * @param connection the number of the connection
     * @param filter the topic filter
     */
    record Unsubscribe(int connection, String filter) implements Received {}

    /**
     * A DISCONNECT.
     *
     * @param connection the number of the connection
     */
    record Disconnect(int connection) implements Received {}

    private final ServerSocket         server;
    private final List<Received>       received          = new CopyOnWriteArrayList<>();
    private final List<Link>           links             = new CopyOnWriteArrayList<>();
    private final Map<Link, String>    heldConnects      = new ConcurrentHashMap<>();
    private final Map<String, Integer> refusedFilters    = new ConcurrentHashMap<>();
    private final Set<String>          unansweredFilters = ConcurrentHashMap.newKeySet();
    private final AtomicInteger        accepted          = new AtomicInteger();
    private volatile boolean           holdingConnects;
    private volatile boolean           leavingUnsubscriptionsUnanswered;
    private volatile Integer           connectRefusal;
    private volatile String            connectRefusalReason;

    FakeMqttBroker() {
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.startVirtualThread(this::accept);
    }

    /**
     * @return the address the MQTT broker listens on
     */
    String host() {
        return server.getInetAddress().getHostAddress();
    }

    /**
     * @return the port the MQTT broker listens on
     */
    int port() {
        return server.getLocalPort();
    }

    /**
     * @return everything the clients sent so far, in the order it arrived
     */
    List<Received> received() {
        return List.copyOf(received);
    }

    /**
     * @param type the kind of packet
     * @param <T> the kind of packet
     * @return the packets of this kind the clients sent so far, in the order they
     * arrived
     */
    <T extends Received> List<T> received(Class<T> type) {
        return received.stream().filter(type::isInstance).map(type::cast).toList();
    }

    /**
     * @return how many connections were accepted so far
     */
    int connections() {
        return accepted.get();
    }

    /**
     * @return the topic filters of the subscriptions the MQTT broker holds for its
     * clients right now
     */
    List<String> subscriptions() {
        val held = new ArrayList<String>();
        for (val link : links) {
            held.addAll(link.filters);
        }
        return held;
    }

    /** Leaves every CONNECT without an answer until the connects are released. */
    void holdConnects() {
        holdingConnects = true;
    }

    /** Accepts the connects that were held back and every later one. */
    void releaseConnects() {
        holdingConnects = false;
        for (val link : List.copyOf(heldConnects.keySet())) {
            val clientId = heldConnects.remove(link);
            if (clientId != null) {
                link.send(connAck(clientId, 0, null));
            }
        }
    }

    /**
     * Refuses every CONNECT from now on.
     *
     * @param reasonCode the reason code of the refusal
     */
    void refuseConnects(int reasonCode) {
        connectRefusal = reasonCode;
    }

    /**
     * Refuses every CONNECT from now on and gives a reason in words.
     *
     * @param reasonCode the reason code of the refusal
     * @param reasonString the reason string of the refusal
     */
    void refuseConnects(int reasonCode, String reasonString) {
        connectRefusalReason = reasonString;
        connectRefusal       = reasonCode;
    }

    /** Leaves every unsubscription without an acknowledgement from now on. */
    void leaveUnsubscriptionsUnanswered() {
        leavingUnsubscriptionsUnanswered = true;
    }

    /**
     * Refuses every subscription to a topic filter from now on.
     *
     * @param filter the topic filter
     * @param reasonCode the reason code of the refusal
     */
    void refuseSubscriptionsTo(String filter, int reasonCode) {
        refusedFilters.put(filter, reasonCode);
    }

    /**
     * Leaves every subscription to a topic filter without an acknowledgement from
     * now on.
     *
     * @param filter the topic filter
     */
    void leaveSubscriptionsUnansweredTo(String filter) {
        unansweredFilters.add(filter);
    }

    /**
     * Publishes a message without a payload format indicator to every client that
     * holds a matching subscription.
     *
     * @param topic the topic
     * @param payload the payload as text
     */
    void publish(String topic, String payload) {
        publish(topic, payload.getBytes(StandardCharsets.UTF_8), null, null);
    }

    /**
     * Publishes a message to every client that holds a matching subscription.
     *
     * @param topic the topic
     * @param payload the payload
     * @param payloadFormatIndicator the payload format indicator, or null without
     * one
     * @param contentType the content type, or null without one
     */
    void publish(String topic, byte[] payload, Integer payloadFormatIndicator, String contentType) {
        val properties = new ByteArrayOutputStream();
        if (payloadFormatIndicator != null) {
            properties.write(PROPERTY_PAYLOAD_FORMAT_INDICATOR);
            properties.write(payloadFormatIndicator);
        }
        if (contentType != null) {
            properties.write(PROPERTY_CONTENT_TYPE);
            writeText(properties, contentType);
        }
        val body = new ByteArrayOutputStream();
        writeText(body, topic);
        writeVariableByteInteger(body, properties.size());
        body.writeBytes(properties.toByteArray());
        body.writeBytes(payload);
        val packet = packet(HEADER_PUBLISH, body.toByteArray());
        val sentTo = MqttTopic.of(topic);
        for (val link : links) {
            if (link.filters.stream().anyMatch(filter -> MqttTopicFilter.of(filter).matches(sentTo))) {
                link.send(packet);
            }
        }
    }

    /** Cuts every connection without a DISCONNECT. */
    void cutConnections() {
        for (val link : links) {
            link.close();
        }
    }

    @Override
    public void close() {
        try {
            server.close();
        } catch (IOException e) {
            // A server socket that does not close takes no further connection either.
        } finally {
            cutConnections();
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                val socket = server.accept();
                val link   = new Link(accepted.incrementAndGet(), socket);
                links.add(link);
                Thread.startVirtualThread(() -> serve(link));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Link link) {
        try (val in = new DataInputStream(new BufferedInputStream(link.socket.getInputStream()))) {
            for (var first = in.read(); first >= 0; first = in.read()) {
                val body = in.readNBytes(readVariableByteInteger(in::readUnsignedByte));
                handle(link, first >> 4, ByteBuffer.wrap(body));
            }
        } catch (IOException | RuntimeException e) {
            // The connection ended, or the client does not speak MQTT, as a client that
            // starts with a TLS handshake.
        } finally {
            link.close();
            links.remove(link);
            heldConnects.remove(link);
        }
    }

    private void handle(Link link, int type, ByteBuffer body) {
        switch (type) {
        case TYPE_CONNECT     -> onConnect(link, body);
        case TYPE_SUBSCRIBE   -> onSubscribe(link, body);
        case TYPE_UNSUBSCRIBE -> onUnsubscribe(link, body);
        case TYPE_PINGREQ     -> link.send(packet(HEADER_PINGRESP, new byte[0]));
        case TYPE_DISCONNECT  -> {
            received.add(new Disconnect(link.number));
            link.close();
        }
        default               -> {
            // Acknowledgements of the client need no answer.
        }
        }
    }

    private void onConnect(Link link, ByteBuffer body) {
        readText(body);
        body.get();
        val flags = body.get() & 0xFF;
        body.getShort();
        val maximumPacketSize = maximumPacketSizeOf(slice(body, readVariableByteInteger(body::get)));
        val clientId          = readText(body);
        if ((flags & FLAG_WILL) != 0) {
            throw new IllegalStateException("The MQTT broker of the tests reads no CONNECT with a will.");
        }
        val username = (flags & FLAG_USERNAME) == 0 ? null : readText(body);
        val password = (flags & FLAG_PASSWORD) == 0 ? null : readText(body);
        received.add(new Connect(link.number, clientId, username, password, maximumPacketSize));
        val refusal = connectRefusal;
        if (refusal != null) {
            link.send(connAck(clientId, refusal, connectRefusalReason));
            link.close();
        } else if (holdingConnects) {
            heldConnects.put(link, clientId);
        } else {
            link.send(connAck(clientId, 0, null));
        }
    }

    private void onSubscribe(Link link, ByteBuffer body) {
        val packetId = body.getShort();
        slice(body, readVariableByteInteger(body::get));
        val reasonCodes = new ByteArrayOutputStream();
        val granted     = new ArrayList<String>();
        var answered    = true;
        while (body.hasRemaining()) {
            val filter = readText(body);
            val qos    = body.get() & 0x03;
            received.add(new Subscribe(link.number, filter, qos));
            answered &= !unansweredFilters.contains(filter);
            val refusal = refusedFilters.get(filter);
            if (refusal == null) {
                granted.add(filter);
                reasonCodes.write(qos);
            } else {
                reasonCodes.write(refusal);
            }
        }
        if (answered) {
            link.filters.addAll(granted);
            link.send(acknowledgement(HEADER_SUBACK, packetId, reasonCodes.toByteArray()));
        }
    }

    private void onUnsubscribe(Link link, ByteBuffer body) {
        val packetId = body.getShort();
        slice(body, readVariableByteInteger(body::get));
        val reasonCodes = new ByteArrayOutputStream();
        while (body.hasRemaining()) {
            val filter = readText(body);
            received.add(new Unsubscribe(link.number, filter));
            link.filters.remove(filter);
            reasonCodes.write(0);
        }
        if (!leavingUnsubscriptionsUnanswered) {
            link.send(acknowledgement(HEADER_UNSUBACK, packetId, reasonCodes.toByteArray()));
        }
    }

    private static Long maximumPacketSizeOf(ByteBuffer properties) {
        Long maximumPacketSize = null;
        while (properties.hasRemaining()) {
            switch (properties.get() & 0xFF) {
            case PROPERTY_MAXIMUM_PACKET_SIZE                                                ->
                maximumPacketSize = properties.getInt() & 0xFFFF_FFFFL;
            case PROPERTY_SESSION_EXPIRY_INTERVAL                                            -> properties.getInt();
            case PROPERTY_RECEIVE_MAXIMUM, PROPERTY_TOPIC_ALIAS_MAXIMUM                      -> properties.getShort();
            case PROPERTY_REQUEST_RESPONSE_INFORMATION, PROPERTY_REQUEST_PROBLEM_INFORMATION -> properties.get();
            default                                                                          ->
                throw new IllegalStateException(
                        "The MQTT broker of the tests does not read this property of a CONNECT.");
            }
        }
        return maximumPacketSize;
    }

    private static byte[] connAck(String clientId, int reasonCode, String reasonString) {
        val properties = new ByteArrayOutputStream();
        if (clientId.isEmpty()) {
            properties.write(PROPERTY_ASSIGNED_CLIENT_IDENTIFIER);
            writeText(properties, "assigned-by-the-mqtt-broker");
        }
        if (reasonString != null) {
            properties.write(PROPERTY_REASON_STRING);
            writeText(properties, reasonString);
        }
        val body = new ByteArrayOutputStream();
        body.write(0);
        body.write(reasonCode);
        writeVariableByteInteger(body, properties.size());
        body.writeBytes(properties.toByteArray());
        return packet(HEADER_CONNACK, body.toByteArray());
    }

    private static byte[] acknowledgement(int header, short packetId, byte[] reasonCodes) {
        val body = new ByteArrayOutputStream();
        body.write(packetId >> 8);
        body.write(packetId);
        body.write(0);
        body.writeBytes(reasonCodes);
        return packet(header, body.toByteArray());
    }

    private static byte[] packet(int header, byte[] body) {
        val packet = new ByteArrayOutputStream();
        packet.write(header);
        writeVariableByteInteger(packet, body.length);
        packet.writeBytes(body);
        return packet.toByteArray();
    }

    private static void writeText(ByteArrayOutputStream out, String text) {
        val bytes = text.getBytes(StandardCharsets.UTF_8);
        out.write(bytes.length >> 8);
        out.write(bytes.length);
        out.writeBytes(bytes);
    }

    private static void writeVariableByteInteger(ByteArrayOutputStream out, int value) {
        var rest = value;
        do {
            val digit = rest % 128;
            rest /= 128;
            out.write(rest > 0 ? digit | 0x80 : digit);
        } while (rest > 0);
    }

    private static String readText(ByteBuffer in) {
        val bytes = new byte[in.getShort() & 0xFFFF];
        in.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static ByteBuffer slice(ByteBuffer in, int length) {
        val slice = in.slice(in.position(), length);
        in.position(in.position() + length);
        return slice;
    }

    private static <E extends Exception> int readVariableByteInteger(ByteSource<E> in) throws E {
        var value = 0;
        var shift = 0;
        int digit;
        do {
            digit  = in.next();
            value |= (digit & 0x7F) << shift;
            shift += 7;
        } while ((digit & 0x80) != 0);
        return value;
    }

    /** Where the bytes of a variable byte integer are read from. */
    @FunctionalInterface
    private interface ByteSource<E extends Exception> {
        int next() throws E;
    }

    /** One connection of a client. */
    private static final class Link {
        private final int         number;
        private final Socket      socket;
        private final Set<String> filters = ConcurrentHashMap.newKeySet();

        private Link(int number, Socket socket) {
            this.number = number;
            this.socket = socket;
        }

        private synchronized void send(byte[] packet) {
            try {
                val out = socket.getOutputStream();
                out.write(packet);
                out.flush();
            } catch (IOException e) {
                // The client is gone, which the reader of the connection notices.
            }
        }

        private void close() {
            try {
                socket.close();
            } catch (IOException e) {
                // A socket that does not close is of no use to anyone either.
            }
        }
    }
}
