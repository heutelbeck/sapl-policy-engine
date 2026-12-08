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

import static io.sapl.node.http.ProblemResponses.isForOpenIdAuthorizationApi;
import static io.sapl.node.http.ProblemResponses.sendProblem;

import java.io.IOException;

import org.jspecify.annotations.NonNull;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;

import io.sapl.node.auth.http.HttpAuthenticationException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;

/**
 * Answers a failed authentication with a problem detail of RFC 9457. The
 * status and the headers, the challenge in {@code WWW-Authenticate} included,
 * are those the wrapped entry point of Spring Security sets. On the OpenID
 * Authorization API the wrapped entry point answers alone.
 */
@RequiredArgsConstructor
final class ProblemDetailAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final AuthenticationEntryPoint standard;

    @Override
    public void commence(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
            @NonNull AuthenticationException exception) throws IOException, ServletException {
        if (isForOpenIdAuthorizationApi(request)) {
            standard.commence(request, response, exception);
            return;
        }
        standard.commence(request, new StatusOnlyResponse(response), exception);
        sendProblem(request, response, response.getStatus(), HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED);
    }
}
