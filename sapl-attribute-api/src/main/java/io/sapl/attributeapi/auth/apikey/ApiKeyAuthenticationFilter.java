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
package io.sapl.attributeapi.auth.apikey;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Extracts a "Bearer sapl_..." API key from the Authorization header and
 * authenticates it. Requests without that prefix are passed through
 * unchanged so other configured mechanisms (Basic, OAuth2) get a chance to
 * handle them.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    public static final String API_KEY_PREFIX = "Bearer sapl_";

    private static final String BEARER_PREFIX = "Bearer ";

    private final AuthenticationManager    authenticationManager;
    private final AuthenticationEntryPoint authenticationEntryPoint;

    /**
     * Create the api key authentication filter object for the Attribute API server.
     *
     * @param authenticationManager authenticates the extracted API key.
     * @param authenticationEntryPoint answers failed authentication with HTTP 401.
     */
    public ApiKeyAuthenticationFilter(AuthenticationManager authenticationManager,
            AuthenticationEntryPoint authenticationEntryPoint) {
        this.authenticationManager    = authenticationManager;
        this.authenticationEntryPoint = authenticationEntryPoint;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        val authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith(API_KEY_PREFIX)) {
            chain.doFilter(request, response);
            return;
        }

        // Strip the Bearer away to get the key
        val key = authHeader.substring(BEARER_PREFIX.length());

        try {
            val authenticated = authenticationManager
                    .authenticate(UsernamePasswordAuthenticationToken.unauthenticated(key, key));
            SecurityContextHolder.getContext().setAuthentication(authenticated);
            chain.doFilter(request, response);
        } catch (AuthenticationException e) {
            SecurityContextHolder.clearContext();
            authenticationEntryPoint.commence(request, response, e);
        }
    }
}
