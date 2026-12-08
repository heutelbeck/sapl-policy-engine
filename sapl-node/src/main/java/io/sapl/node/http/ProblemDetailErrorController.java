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

import static io.sapl.node.http.ProblemResponses.isForOpenIdAuthorizationApi;
import static io.sapl.node.http.ProblemResponses.problem;
import static io.sapl.node.http.ProblemResponses.sendProblem;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.web.WebProperties;
import org.springframework.boot.webmvc.autoconfigure.error.BasicErrorController;
import org.springframework.boot.webmvc.autoconfigure.error.ErrorViewResolver;
import org.springframework.boot.webmvc.error.ErrorAttributes;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.servlet.ModelAndView;

import io.sapl.node.auth.http.HttpAuthenticationException;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.val;

/**
 * Answers the errors Spring hands to the error path, such as an unknown path,
 * a method a path does not take or a failed authentication, with a problem
 * detail of RFC 9457. The status and the headers already set, such as
 * {@code Allow} and {@code WWW-Authenticate}, stay as they are. The detail is a
 * fixed sentence of the node per status, never the message of an exception.
 * An error of the OpenID Authorization API is answered by the standard handling
 * of Spring Boot, as its specification says.
 */
@Controller
class ProblemDetailErrorController extends BasicErrorController {

    static final String ERROR_NOT_FOUND  = "The node offers nothing at this path.";
    static final String ERROR_UNEXPECTED = "An unexpected error occurred.";

    ProblemDetailErrorController(ErrorAttributes errorAttributes,
            WebProperties webProperties,
            List<ErrorViewResolver> errorViewResolvers) {
        super(errorAttributes, webProperties.getError(), errorViewResolvers);
    }

    /**
     * Answers an error for a client that asks for HTML, such as a browser, with
     * the same problem detail as every other client.
     */
    @Override
    public @Nullable ModelAndView errorHtml(@NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response) {
        if (isErrorOfOpenIdAuthorizationApi(request)) {
            return super.errorHtml(request, response);
        }
        val status = getStatus(request);
        try {
            sendProblem(request, response, status.value(), detailOf(status));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return null;
    }

    @Override
    public @NonNull ResponseEntity<Map<String, @Nullable Object>> error(@NonNull HttpServletRequest request) {
        if (isErrorOfOpenIdAuthorizationApi(request)) {
            return super.error(request);
        }
        val status = getStatus(request);
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(status.value(), detailOf(status)));
    }

    private static boolean isErrorOfOpenIdAuthorizationApi(HttpServletRequest request) {
        return request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String requestUri
                && isForOpenIdAuthorizationApi(requestUri, request.getContextPath());
    }

    private static @Nullable String detailOf(HttpStatus status) {
        return switch (status) {
        case UNAUTHORIZED          -> HttpAuthenticationException.ERROR_AUTHENTICATION_FAILED;
        case NOT_FOUND             -> ERROR_NOT_FOUND;
        case INTERNAL_SERVER_ERROR -> ERROR_UNEXPECTED;
        default                    -> null;
        };
    }
}
