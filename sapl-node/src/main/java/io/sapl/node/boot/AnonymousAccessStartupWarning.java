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
package io.sapl.node.boot;

import java.net.InetAddress;
import java.net.UnknownHostException;

import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.autoconfigure.ServerProperties;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import io.sapl.node.NodeApis;
import io.sapl.node.SaplNodeProperties;
import lombok.RequiredArgsConstructor;
import lombok.val;
import lombok.extern.slf4j.Slf4j;

/**
 * Emits a factual WARN when a transport binds to a non-loopback address while
 * anonymous access is permitted ({@code allow-no-auth}). Running without
 * authentication is a legitimate choice when an outer layer owns the trust
 * boundary (a service mesh, a private network segment, or an authenticating
 * reverse proxy), so this is a visible reminder rather than a refusal to
 * start. The warning names what unauthenticated clients may do there:
 * request authorization decisions over the PDP API, and change and read
 * attribute values over the Attribute API. On loopback, when an
 * authentication mode gates access, or when no API is on, the warning stays
 * silent.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class AnonymousAccessStartupWarning {

    private static final String ALL_ADDRESSES     = "all addresses";
    private static final String TRANSPORT_HTTP    = "HTTP server";
    private static final String TRANSPORT_RSOCKET = "RSocket server";

    static final String ATTRIBUTE_ACCESS = "change and read attribute values";
    static final String DECISIONS        = "request authorization decisions";

    static final String WARN_ANONYMOUS_NETWORK_EXPOSURE = "{} is bound to a non-loopback address ({}) while "
            + "anonymous access is enabled (allow-no-auth). Unauthenticated clients that can reach this address may "
            + "{}. Enable an authentication mode, or restrict the bind address to loopback if this exposure is "
            + "unintended.";

    private final SaplNodeProperties properties;
    private final NodeApis           apis;
    private final ServerProperties   server;

    @EventListener
    void onReady(ApplicationReadyEvent event) {
        warnIfAnonymousAndNetworkExposed();
    }

    void warnIfAnonymousAndNetworkExposed() {
        if (!properties.isAllowNoAuth()) {
            return;
        }
        val httpAccess  = httpAccess();
        val httpAddress = server.getAddress();
        if (httpAccess != null && (httpAddress == null || !httpAddress.isLoopbackAddress())) {
            log.warn(WARN_ANONYMOUS_NETWORK_EXPOSURE, TRANSPORT_HTTP,
                    httpAddress == null ? ALL_ADDRESSES : httpAddress.getHostAddress(), httpAccess);
        }
        val rsocket = properties.getRsocket();
        if (apis.rsocket() && !rsocket.usesUnixSocket() && isNetworkExposed(rsocket.getAddress())) {
            log.warn(WARN_ANONYMOUS_NETWORK_EXPOSURE, TRANSPORT_RSOCKET, rsocket.getAddress(), DECISIONS);
        }
    }

    /** What clients may do over HTTP, or {@code null} if no API is on. */
    private @Nullable String httpAccess() {
        if (apis.pdp() && apis.attributes()) {
            return DECISIONS + " and " + ATTRIBUTE_ACCESS;
        }
        if (apis.pdp()) {
            return DECISIONS;
        }
        if (apis.attributes()) {
            return ATTRIBUTE_ACCESS;
        }
        return null;
    }

    private static boolean isNetworkExposed(String address) {
        if (address == null || address.isBlank()) {
            return false;
        }
        try {
            return !InetAddress.getByName(address.trim()).isLoopbackAddress();
        } catch (UnknownHostException e) {
            // Treat an unresolvable address as exposed rather than silently ignore a
            // misconfiguration.
            return true;
        }
    }

}
