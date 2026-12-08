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
package io.sapl.node.auth;

import java.io.IOException;

import org.jspecify.annotations.NonNull;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * Asks for every kind of credentials the node accepts. The challenges in
 * {@code WWW-Authenticate} are those of {@link AuthenticationChallenges}. The
 * status and the body are those of the entry point that answers the refusal.
 *
 * @param answering the entry point that answers the refusal
 * @param challenges the challenges of the node
 */
record ChallengesEntryPoint(AuthenticationEntryPoint answering, AuthenticationChallenges challenges)
        implements AuthenticationEntryPoint {

    @Override
    public void commence(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
            @NonNull AuthenticationException exception) throws IOException, ServletException {
        challenges.addTo(request, response, exception);
        answering.commence(request, new WithoutChallengeResponse(response), exception);
    }

    /**
     * Passes on everything an entry point does but its challenge, which is
     * already set with the others.
     */
    private static final class WithoutChallengeResponse extends HttpServletResponseWrapper {

        WithoutChallengeResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setHeader(String name, String value) {
            if (!HttpHeaders.WWW_AUTHENTICATE.equalsIgnoreCase(name)) {
                super.setHeader(name, value);
            }
        }

        @Override
        public void addHeader(String name, String value) {
            if (!HttpHeaders.WWW_AUTHENTICATE.equalsIgnoreCase(name)) {
                super.addHeader(name, value);
            }
        }
    }
}
