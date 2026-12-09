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

import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.resource.BearerTokenErrors;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;

import io.sapl.node.auth.http.HttpAuthenticationException;
import lombok.val;

@DisplayName("Problem details of Spring Security")
class ProblemDetailSecurityHandlersTests {

    private static final String ATTRIBUTE_API = "/api/attributes/read";
    private static final String OPENID_API    = "/access/v1/evaluation";

    @Nested
    @DisplayName("a failed authentication")
    class FailedAuthentication {

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.node.auth.ProblemDetailSecurityHandlersTests#entryPoints")
        @DisplayName("is a problem detail with the status and the challenge of the entry point of Spring Security")
        void whenAuthenticationFailsThenProblemDetailWithStandardChallenge(String name,
                AuthenticationEntryPoint standard) throws Exception {
            val exception = new BadCredentialsException("internal reason");
            val expected  = new MockHttpServletResponse();
            standard.commence(request(ATTRIBUTE_API), expected, exception);
            val response = new MockHttpServletResponse();

            new ProblemDetailAuthenticationEntryPoint(standard).commence(request(ATTRIBUTE_API), response, exception);

            assertThat(response).satisfies(
                    actual -> assertProblemDetail(actual, HttpStatus.UNAUTHORIZED,
                            HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED),
                    actual -> assertThat(actual.getHeaders(HttpHeaders.WWW_AUTHENTICATE))
                            .isEqualTo(expected.getHeaders(HttpHeaders.WWW_AUTHENTICATE)).isNotEmpty());
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.node.auth.ProblemDetailSecurityHandlersTests#entryPoints")
        @DisplayName("on the OpenID Authorization API is answered by the entry point of Spring Security alone")
        void whenAuthenticationFailsOnOpenIdAuthorizationApiThenStandardAnswer(String name,
                AuthenticationEntryPoint standard) throws Exception {
            val exception = new OAuth2AuthenticationException(BearerTokenErrors.invalidToken("expired"));
            val expected  = new MockHttpServletResponse();
            standard.commence(request(OPENID_API), expected, exception);
            val response = new MockHttpServletResponse();

            new ProblemDetailAuthenticationEntryPoint(standard).commence(request(OPENID_API), response, exception);

            assertSameAnswer(response, expected);
        }
    }

    @Nested
    @DisplayName("a denied access")
    class DeniedAccess {

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.node.auth.ProblemDetailSecurityHandlersTests#accessDeniedHandlers")
        @DisplayName("is a problem detail with the status and the headers of the handler of Spring Security")
        void whenAccessDeniedThenProblemDetailWithStandardHeaders(String name, AccessDeniedHandler standard)
                throws Exception {
            val exception = new AccessDeniedException("internal reason");
            val expected  = new MockHttpServletResponse();
            standard.handle(request(ATTRIBUTE_API), expected, exception);
            val response = new MockHttpServletResponse();

            new ProblemDetailAccessDeniedHandler(standard).handle(request(ATTRIBUTE_API), response, exception);

            assertThat(response).satisfies(actual -> assertProblemDetail(actual, HttpStatus.FORBIDDEN, null),
                    actual -> assertThat(actual.getHeaders(HttpHeaders.WWW_AUTHENTICATE))
                            .isEqualTo(expected.getHeaders(HttpHeaders.WWW_AUTHENTICATE)));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.node.auth.ProblemDetailSecurityHandlersTests#accessDeniedHandlers")
        @DisplayName("on the OpenID Authorization API is answered by the handler of Spring Security alone")
        void whenAccessDeniedOnOpenIdAuthorizationApiThenStandardAnswer(String name, AccessDeniedHandler standard)
                throws Exception {
            val exception = new AccessDeniedException("internal reason");
            val expected  = new MockHttpServletResponse();
            standard.handle(request(OPENID_API), expected, exception);
            val response = new MockHttpServletResponse();

            new ProblemDetailAccessDeniedHandler(standard).handle(request(OPENID_API), response, exception);

            assertSameAnswer(response, expected);
        }
    }

    static Stream<Arguments> entryPoints() {
        val basic = new BasicAuthenticationEntryPoint();
        basic.setRealmName("Realm");
        return Stream.of(arguments("Bearer", new BearerTokenAuthenticationEntryPoint()), arguments("Basic", basic));
    }

    static Stream<Arguments> accessDeniedHandlers() {
        return Stream.of(arguments("Bearer", new BearerTokenAccessDeniedHandler()),
                arguments("default", new AccessDeniedHandlerImpl()));
    }

    private static MockHttpServletRequest request(String path) {
        return new MockHttpServletRequest("POST", path);
    }

    private static void assertSameAnswer(MockHttpServletResponse response, MockHttpServletResponse expected)
            throws Exception {
        assertThat(response).satisfies(actual -> {
            assertThat(actual.getStatus()).isEqualTo(expected.getStatus());
            assertThat(actual.getErrorMessage()).isEqualTo(expected.getErrorMessage());
            assertThat(actual.getHeaders(HttpHeaders.WWW_AUTHENTICATE))
                    .isEqualTo(expected.getHeaders(HttpHeaders.WWW_AUTHENTICATE));
            assertThat(actual.getContentAsString()).isEqualTo(expected.getContentAsString());
        });
    }
}
