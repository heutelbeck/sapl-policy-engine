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
package io.sapl.node.auth.http;

import java.io.IOException;
import java.time.Instant;

import org.jspecify.annotations.Nullable;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Per-request authentication for the bypass-Spring HTTP PDP endpoint.
 * Inspects the {@code Authorization} header, validates against the configured
 * user store, and returns the resolved tenant identifier. Implementations are
 * expected to cache results so that line-rate request throughput does not
 * pay an Argon2 verification per request.
 */
public interface HttpAuthHandler {

    /**
     * Authenticates the request and resolves the PDP id.
     *
     * @param request the incoming servlet request
     * @return the authentication result carrying the resolved PDP id
     * @throws HttpAuthenticationException when authentication is required and
     * fails, or when no credentials are supplied while at least one
     * authentication mechanism is mandatory
     */
    HttpAuthResult authenticate(HttpServletRequest request);

    /**
     * Asks a refused request for credentials: adds to the response the
     * challenges in {@code WWW-Authenticate} of every kind of credentials the
     * node accepts, as the other APIs of the node send them. A refused bearer
     * token is told why, as OAuth2 tells it on the other APIs.
     *
     * @param request the refused request
     * @param response the response to the refused request
     * @param refusal the refusal of {@link #authenticate}
     * @throws IOException if a challenge cannot be written
     * @throws ServletException if a challenge cannot be built
     */
    void challenge(HttpServletRequest request, HttpServletResponse response, HttpAuthenticationException refusal)
            throws IOException, ServletException;

    /**
     * Result of a successful authentication.
     *
     * @param pdpId the tenant identifier to use for the PDP call
     * @param expiresAt the credential expiry instant (JWT exp), or null when the
     * credential does not expire (basic auth, api key)
     */
    record HttpAuthResult(String pdpId, @Nullable Instant expiresAt) {}
}
