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
package io.sapl.playground.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import lombok.val;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CORS filter that allows cross-origin requests to the web component and
 * Vaadin UIDL/push endpoints. Required for embedding the exported
 * {@code <sapl-playground>} custom element on external sites.
 */
@Component
class WebComponentCorsFilter extends OncePerRequestFilter {

    private static final String ALLOWED_HEADERS = "Content-Type, Accept, X-Requested-With, v-r";
    private static final String ORIGIN          = "Origin";
    private static final String VARY            = "Vary";

    private final Set<String> allowedOrigins;

    WebComponentCorsFilter(EmbedCorsProperties properties) {
        this.allowedOrigins = Set.copyOf(properties.allowedOrigins());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (allowedOrigins.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        val origin        = request.getHeader(ORIGIN);
        val matchedOrigin = origin != null ? findAllowedOrigin(origin) : null;
        // An allowed origin gets the allow-origin headers, every other request
        // gets none. So every answer varies by Origin, also the answer to a
        // request without one. Otherwise the cache of a browser gives a file it
        // loaded for the playground itself, without these headers, to a page
        // that embeds the playground, where it is then blocked.
        val varying = new VaryingByOrigin(response);
        if (matchedOrigin != null) {
            response.setHeader("Access-Control-Allow-Origin", matchedOrigin);
            response.setHeader("Access-Control-Allow-Credentials", "true");
            if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
                response.setHeader("Access-Control-Allow-Methods", "GET, POST");
                response.setHeader("Access-Control-Allow-Headers", ALLOWED_HEADERS);
                response.setStatus(HttpServletResponse.SC_OK);
                return;
            }
        }
        chain.doFilter(request, varying);
    }

    private String findAllowedOrigin(String origin) {
        for (val allowed : allowedOrigins) {
            if (allowed.equals(origin)) {
                return allowed;
            }
        }
        return null;
    }

    /**
     * Keeps Origin in the Vary header of an answer. A handler that sets Vary
     * itself, as the one of the static files does for Accept-Encoding, would
     * otherwise replace it.
     */
    private static final class VaryingByOrigin extends HttpServletResponseWrapper {

        VaryingByOrigin(HttpServletResponse response) {
            super(response);
            response.addHeader(VARY, ORIGIN);
        }

        @Override
        public void setHeader(String name, String value) {
            if (VARY.equalsIgnoreCase(name)) {
                super.setHeader(name, withOrigin(value));
            } else {
                super.setHeader(name, value);
            }
        }

        private static String withOrigin(String vary) {
            if (vary == null || vary.isBlank()) {
                return ORIGIN;
            }
            for (val field : vary.split(",")) {
                val name = field.trim().toLowerCase(Locale.ROOT);
                if ("*".equals(name) || ORIGIN.toLowerCase(Locale.ROOT).equals(name)) {
                    return vary;
                }
            }
            return vary + ", " + ORIGIN;
        }
    }

    /**
     * The sites that may embed the playground.
     *
     * @param allowedOrigins the origins that may load the web component and the
     * embed resources across origins
     */
    @ConfigurationProperties(prefix = "sapl.embed.cors")
    record EmbedCorsProperties(@DefaultValue( {}) List<String> allowedOrigins){}
}
