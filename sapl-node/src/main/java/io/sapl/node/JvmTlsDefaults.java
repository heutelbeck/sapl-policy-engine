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
package io.sapl.node;

import java.util.Map;
import java.util.Properties;

import lombok.experimental.UtilityClass;

/**
 * TLS settings of the JDK that the node sets for itself before any TLS
 * connection exists. They apply to every TLS endpoint of the node, the HTTP
 * server and the RSocket server alike. A value the operator sets with
 * {@code -D} on the command line takes precedence. The native image reads
 * these properties while it is built, so its build arguments carry the same
 * values.
 */
@UtilityClass
class JvmTlsDefaults {

    static final String NAMED_GROUPS                = "jdk.tls.namedGroups";
    static final String REJECT_CLIENT_RENEGOTIATION = "jdk.tls.rejectClientInitiatedRenegotiation";
    static final String SIGNATURE_SCHEMES           = "jdk.tls.server.SignatureSchemes";

    /**
     * The defaults by property name. A client that starts a renegotiation can
     * make the server do the expensive part of a handshake again and again on
     * one connection. The groups put the post-quantum hybrid first, then the
     * classic curves every client supports. A JDK that does not know a group
     * skips it. The signature schemes leave out SHA-1 and SHA-224.
     */
    static final Map<String, String> DEFAULTS = Map.of(REJECT_CLIENT_RENEGOTIATION, "true", NAMED_GROUPS,
            "X25519MLKEM768,x25519,secp256r1,secp384r1", SIGNATURE_SCHEMES,
            "ecdsa_secp256r1_sha256,ecdsa_secp384r1_sha384,ecdsa_secp521r1_sha512,ed25519,ed448,"
                    + "rsa_pss_rsae_sha256,rsa_pss_rsae_sha384,rsa_pss_rsae_sha512,"
                    + "rsa_pss_pss_sha256,rsa_pss_pss_sha384,rsa_pss_pss_sha512,"
                    + "rsa_pkcs1_sha256,rsa_pkcs1_sha384,rsa_pkcs1_sha512");

    /**
     * Sets the defaults in the given properties where they are not set yet.
     *
     * @param properties the system properties of the JVM
     */
    static void applyTo(Properties properties) {
        DEFAULTS.forEach(properties::putIfAbsent);
    }
}
