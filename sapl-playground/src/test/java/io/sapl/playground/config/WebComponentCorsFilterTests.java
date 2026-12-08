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

import static org.assertj.core.api.Assertions.assertThat;

import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import io.sapl.playground.config.WebComponentCorsFilter.EmbedCorsProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;

@DisplayName("Web component CORS filter")
class WebComponentCorsFilterTests {

    private static final String ALLOWED_ORIGIN = "https://embedder.example.org";

    private static WebComponentCorsFilter filterAllowing(String origin) {
        return new WebComponentCorsFilter(new EmbedCorsProperties(List.of(origin)));
    }

    @Test
    @DisplayName("reflecting an allowed origin also emits Vary: Origin so shared caches cannot serve one origin's CORS headers to another")
    void whenOriginAllowedThenVaryOriginHeaderIsEmitted() throws Exception {
        val filter  = filterAllowing(ALLOWED_ORIGIN);
        val request = new MockHttpServletRequest("GET", "/embed");
        request.addHeader("Origin", ALLOWED_ORIGIN);
        val response = new MockHttpServletResponse();

        filter.doFilterInternal(request, response, new MockFilterChain());

        assertThat(response).satisfies(reflected -> {
            assertThat(reflected.getHeader("Access-Control-Allow-Origin")).isEqualTo(ALLOWED_ORIGIN);
            assertThat(reflected.getHeaders("Vary")).contains("Origin");
        });
    }

    private static MockHttpServletRequest requestFrom(String origin) {
        val request = new MockHttpServletRequest("GET", "/VAADIN/build/chunk.js");
        if (origin != null) {
            request.addHeader("Origin", origin);
        }
        return request;
    }

    private static FilterChain handlerSettingVary(String vary) {
        return (request, response) -> ((HttpServletResponse) response).setHeader("Vary", vary);
    }

    private static List<String> variesBy(MockHttpServletResponse response) {
        return response.getHeaders("Vary").stream().flatMap(header -> Stream.of(header.split(","))).map(String::trim)
                .toList();
    }

    @NullSource
    @ParameterizedTest(name = "Origin of the request: {0}")
    @ValueSource(strings = { ALLOWED_ORIGIN, "https://stranger.example.org" })
    @DisplayName("every answer varies by Origin, so a cache never gives one answer to a request of another origin or of none")
    void whenSitesMayEmbedThenEveryAnswerVariesByOrigin(String origin) throws Exception {
        val response = new MockHttpServletResponse();

        filterAllowing(ALLOWED_ORIGIN).doFilterInternal(requestFrom(origin), response, new MockFilterChain());

        assertThat(variesBy(response)).containsExactly("Origin");
    }

    static Stream<Arguments> varyOfHandlers() {
        return Stream.of(arguments("Accept-Encoding", List.of("Accept-Encoding", "Origin")),
                arguments("Accept-Encoding, User-Agent", List.of("Accept-Encoding", "User-Agent", "Origin")),
                arguments("Origin", List.of("Origin")),
                arguments("accept-encoding, origin", List.of("accept-encoding", "origin")),
                arguments("*", List.of("*")));
    }

    @NullSource
    @ValueSource(strings = ALLOWED_ORIGIN)
    @ParameterizedTest(name = "Origin of the request: {0}")
    @DisplayName("a handler that sets Vary itself, as the one of the static files does, does not remove Origin from it")
    void whenHandlerSetsVaryThenOriginStaysListed(String origin) throws Exception {
        val response = new MockHttpServletResponse();

        filterAllowing(ALLOWED_ORIGIN).doFilterInternal(requestFrom(origin), response,
                handlerSettingVary("Accept-Encoding"));

        assertThat(variesBy(response)).containsExactly("Accept-Encoding", "Origin");
    }

    @MethodSource("varyOfHandlers")
    @ParameterizedTest(name = "Vary of the handler: {0}")
    @DisplayName("Origin is added to the Vary of a handler once and only where it is missing")
    void whenHandlerSetsVaryThenOriginIsListedOnce(String varyOfHandler, List<String> expected) throws Exception {
        val response = new MockHttpServletResponse();

        filterAllowing(ALLOWED_ORIGIN).doFilterInternal(requestFrom(ALLOWED_ORIGIN), response,
                handlerSettingVary(varyOfHandler));

        assertThat(variesBy(response)).containsExactlyElementsOf(expected);
    }

    @Test
    @DisplayName("without a site that may embed, no answer differs by Origin and Vary stays as the handler set it")
    void whenNoSiteMayEmbedThenVaryIsLeftToTheHandler() throws Exception {
        val filter   = new WebComponentCorsFilter(new EmbedCorsProperties(List.of()));
        val response = new MockHttpServletResponse();

        filter.doFilterInternal(requestFrom(ALLOWED_ORIGIN), response, handlerSettingVary("Accept-Encoding"));

        assertThat(variesBy(response)).containsExactly("Accept-Encoding");
    }
}
