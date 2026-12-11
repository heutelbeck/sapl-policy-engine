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

/**
 * What a connection to an MQTT broker is opened with, after every setting is
 * resolved from the broker configuration, the configuration of the policy
 * information point and the secrets. Streams share a connection only if all of
 * it is equal.
 *
 * @param host the host of the MQTT broker
 * @param port the port of the MQTT broker
 * @param clientId the configured prefix of the client identifier, or null if
 * none is configured. Each connection adds a random part to the prefix
 * @param tls whether the connection is encrypted
 * @param trustedCertificatesFingerprint the fingerprint of the trusted
 * certificates as the secrets hold them, or a marker that is no fingerprint if
 * the secrets hold none or no text
 * @param allowInsecureTransport whether credentials may be sent without
 * encryption
 * @param credentialFingerprint the fingerprint of the user name and the
 * password
 * @param maxPayloadBytes the largest payload of a message in bytes, which the
 * Maximum Packet Size of the connection follows
 */
record ConnectionSettings(
        String host,
        int port,
        String clientId,
        boolean tls,
        String trustedCertificatesFingerprint,
        boolean allowInsecureTransport,
        String credentialFingerprint,
        int maxPayloadBytes) {

    /**
     * What a PUBLISH needs at most around its payload if every field that occurs at
     * most once has its largest size: the fixed header (5), the topic name (65537),
     * the packet identifier (2), the property length (4), the payload format
     * indicator (2), the message expiry interval (5), the topic alias (3), the
     * response topic (65538), the correlation data (65538), one subscription
     * identifier (5) and the content type (65538). User properties and further
     * subscription identifiers have no largest size. They fit as far as the other
     * fields leave room.
     */
    static final int PUBLISH_OVERHEAD_BYTES = 262_177;

    /** The largest packet MQTT can encode. */
    static final int LARGEST_PACKET_BYTES = 268_435_460;

    /**
     * The Maximum Packet Size the client announces to the MQTT broker, which then
     * must not send a larger packet and drops the message instead.
     *
     * @return the payload limit and what a PUBLISH needs around its payload, at
     * most the largest packet MQTT can encode
     */
    int maximumPacketSizeBytes() {
        return (int) Math.min((long) maxPayloadBytes + PUBLISH_OVERHEAD_BYTES, LARGEST_PACKET_BYTES);
    }
}
