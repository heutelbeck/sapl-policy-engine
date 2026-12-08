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
package io.sapl.node.http;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.databind.json.JsonMapper;

/**
 * Answers a request the node refuses with a problem detail of RFC 9457, as
 * {@code application/problem+json}, in the form Spring writes it: without a
 * type, which stands for {@code about:blank}. The detail is a fixed sentence of the
 * node, never the message of an exception, so no internal state reaches the
 * client. The OpenID Authorization API follows its own specification and
 * answers as before.
 */
@UtilityClass
public class ProblemResponses {

    /** The path of the OpenID Authorization API. */
    public static final String OPENID_AUTHORIZATION_API = "/access/v1";

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /**
     * Answers the request with the status and the detail.
     *
     * @param request the refused request
     * @param response its response
     * @param status the HTTP status
     * @param detail the fixed sentence that says why, or {@code null} if the
     * status says all
     * @throws IOException if the answer cannot be written
     */
    public static void sendProblem(HttpServletRequest request, HttpServletResponse response, int status,
            @Nullable String detail) throws IOException {
        if (isForOpenIdAuthorizationApi(request)) {
            if (detail == null) {
                response.sendError(status);
            } else {
                response.sendError(status, detail);
            }
            return;
        }
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8);
        response.getWriter().write(MAPPER.writeValueAsString(problem(status, detail)));
    }

    /**
     * The members of the problem detail of a status with a detail, in the form
     * the node writes it.
     *
     * @param status the HTTP status
     * @param detail the fixed sentence that says why, or {@code null} if the
     * status says all
     * @return the members of the problem detail
     */
    static Map<String, @Nullable Object> problem(int status, @Nullable String detail) {
        val problem = new LinkedHashMap<String, @Nullable Object>();
        problem.put("title", ProblemDetail.forStatus(status).getTitle());
        problem.put("status", status);
        if (detail != null) {
            problem.put("detail", detail);
        }
        return problem;
    }

    /**
     * Whether the request is one of the OpenID Authorization API, which answers
     * its errors as its specification says.
     *
     * @param request the request
     * @return {@code true} if its path lies under
     * {@link #OPENID_AUTHORIZATION_API}
     */
    public static boolean isForOpenIdAuthorizationApi(HttpServletRequest request) {
        return isForOpenIdAuthorizationApi(request.getRequestURI(), request.getContextPath());
    }

    /**
     * Whether a request URI is one of the OpenID Authorization API.
     *
     * @param requestUri the URI of the request, with the context path
     * @param contextPath the context path of the node
     * @return {@code true} if the path lies under
     * {@link #OPENID_AUTHORIZATION_API}
     */
    static boolean isForOpenIdAuthorizationApi(String requestUri, String contextPath) {
        val path = requestUri.substring(Math.min(contextPath.length(), requestUri.length()));
        return OPENID_AUTHORIZATION_API.equals(path) || path.startsWith(OPENID_AUTHORIZATION_API + "/");
    }
}
