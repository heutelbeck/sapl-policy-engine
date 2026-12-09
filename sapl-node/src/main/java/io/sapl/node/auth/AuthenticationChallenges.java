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
import java.util.ArrayList;
import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.DelegatingAuthenticationEntryPoint;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import org.springframework.security.web.util.matcher.RequestHeaderRequestMatcher;

import io.sapl.node.SaplNodeProperties;
import io.sapl.node.auth.http.HttpAuthenticationException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import lombok.val;

/**
 * The challenges in {@code WWW-Authenticate} that name every kind of
 * credentials a node accepts. HTTP Basic comes first, then Bearer for OAuth2
 * and API keys. OAuth2 and API keys share the Bearer scheme, so it is named
 * once, with what OAuth2 sends when it is on. Each challenge is written by an
 * entry point of Spring Security. A script that sends
 * {@code X-Requested-With: XMLHttpRequest} is not asked for HTTP Basic, so a
 * browser shows no login dialog.
 */
public final class AuthenticationChallenges {

    private static final String BASIC_REALM      = "Realm";
    private static final String X_REQUESTED_WITH = "X-Requested-With";
    private static final String XML_HTTP_REQUEST = "XMLHttpRequest";

    private final List<AuthenticationEntryPoint> schemes;

    private AuthenticationChallenges(List<AuthenticationEntryPoint> schemes) {
        this.schemes = List.copyOf(schemes);
    }

    /**
     * Creates the challenges of the kinds of credentials a node accepts.
     *
     * @param properties the node configuration with the allowed kinds of
     * credentials
     * @return the challenges, none for a node that accepts requests without
     * credentials only
     */
    public static AuthenticationChallenges of(SaplNodeProperties properties) {
        val schemes = new ArrayList<AuthenticationEntryPoint>();
        if (properties.isAllowBasicAuth()) {
            schemes.add(basicScheme());
        }
        if (properties.isAllowOauth2Auth()) {
            schemes.add(new BearerTokenAuthenticationEntryPoint());
        } else if (properties.isAllowApiKeyAuth()) {
            schemes.add(new BearerChallengeEntryPoint());
        }
        return new AuthenticationChallenges(schemes);
    }

    /**
     * Adds the challenges for a request without valid credentials to the
     * response, and sets nothing else.
     *
     * @param request the refused request
     * @param response the response to the refused request
     * @throws IOException if an entry point fails to write
     * @throws ServletException if an entry point fails
     */
    public void addTo(HttpServletRequest request, HttpServletResponse response) throws IOException, ServletException {
        addTo(request, response,
                new InsufficientAuthenticationException(HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED));
    }

    /**
     * Adds the challenges for a refusal to the response, and sets nothing else.
     * An entry point that knows the refusal, such as OAuth2 for a refused
     * token, says in its challenge why.
     *
     * @param request the refused request
     * @param response the response to the refused request
     * @param refusal why the credentials were refused
     * @throws IOException if an entry point fails to write
     * @throws ServletException if an entry point fails
     */
    public void addTo(HttpServletRequest request, HttpServletResponse response, AuthenticationException refusal)
            throws IOException, ServletException {
        val challenges = new ChallengesOnlyResponse(response);
        for (val scheme : schemes) {
            scheme.commence(request, challenges, refusal);
        }
        for (val challenge : challenges.challenges) {
            response.addHeader(HttpHeaders.WWW_AUTHENTICATE, challenge);
        }
    }

    /**
     * @return the entry point of the first kind of credentials
     */
    AuthenticationEntryPoint first() {
        return schemes.getFirst();
    }

    /**
     * HTTP Basic as Spring Security configures it by default: the realm
     * {@code Realm}, and no challenge for a script.
     */
    private static AuthenticationEntryPoint basicScheme() {
        val basic = new BasicAuthenticationEntryPoint();
        basic.setRealmName(BASIC_REALM);
        return DelegatingAuthenticationEntryPoint.builder()
                .addEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED),
                        new RequestHeaderRequestMatcher(X_REQUESTED_WITH, XML_HTTP_REQUEST))
                .defaultEntryPoint(basic).build();
    }

    /**
     * Keeps the challenges an entry point sets and nothing else it does.
     */
    private static final class ChallengesOnlyResponse extends HttpServletResponseWrapper {

        private final List<String> challenges = new ArrayList<>();

        ChallengesOnlyResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void setHeader(String name, String value) {
            addHeader(name, value);
        }

        @Override
        public void addHeader(String name, String value) {
            if (HttpHeaders.WWW_AUTHENTICATE.equalsIgnoreCase(name)) {
                challenges.add(value);
            }
        }

        @Override
        public void setStatus(int status) {
            // The status is not a challenge.
        }

        @Override
        public void sendError(int status) {
            // The error is not a challenge.
        }

        @Override
        public void sendError(int status, String message) {
            // The error is not a challenge.
        }
    }
}
