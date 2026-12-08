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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatObject;

import java.net.http.HttpResponse;

import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.ResultMatcher;

import lombok.experimental.UtilityClass;
import lombok.val;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Checks that a refused request is answered with a problem detail of RFC 9457
 * in the form of the node: {@code application/problem+json} with the type if
 * the problem has one of its own, the title of the status, the status and, if
 * there is one, the detail. No other member, such as an instance, is sent.
 */
@UtilityClass
public class ProblemDetailAssertions {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /**
     * Asserts that the response is exactly the problem detail of the status
     * with the detail and without a type.
     *
     * @param response the response
     * @param status the expected status
     * @param detail the expected detail, or {@code null} if there is none
     * @throws Exception if the body cannot be read
     */
    public static void assertProblemDetail(MockHttpServletResponse response, HttpStatus status, @Nullable String detail)
            throws Exception {
        assertProblemDetail(response, null, status, detail);
    }

    /**
     * Asserts that the response is exactly the problem detail of the type and
     * the status with the detail.
     *
     * @param response the response
     * @param type the expected type, or {@code null} for {@code about:blank}
     * @param status the expected status
     * @param detail the expected detail, or {@code null} if there is none
     * @throws Exception if the body cannot be read
     */
    public static void assertProblemDetail(MockHttpServletResponse response, @Nullable String type, HttpStatus status,
            @Nullable String detail) throws Exception {
        assertThat(problemDetailOf(response, status)).isEqualTo(expected(type, status, detail));
    }

    /**
     * The problem detail of the status with the detail and without a type, as
     * a matcher of {@code MockMvc}.
     *
     * @param status the expected status
     * @param detail the expected detail, or {@code null} if there is none
     * @return the matcher
     */
    public static ResultMatcher problemDetail(HttpStatus status, @Nullable String detail) {
        return problemDetail(null, status, detail);
    }

    /**
     * The problem detail of the type and the status with the detail, as a
     * matcher of {@code MockMvc}.
     *
     * @param type the expected type, or {@code null} for {@code about:blank}
     * @param status the expected status
     * @param detail the expected detail, or {@code null} if there is none
     * @return the matcher
     */
    public static ResultMatcher problemDetail(@Nullable String type, HttpStatus status, @Nullable String detail) {
        return result -> assertProblemDetail(result.getResponse(), type, status, detail);
    }

    /**
     * Asserts that the answer of a node over the network is exactly the
     * problem detail of the status with the detail and without a type.
     *
     * @param response the answer
     * @param status the expected status
     * @param detail the expected detail, or {@code null} if there is none
     */
    public static void assertProblemDetail(HttpResponse<String> response, HttpStatus status, @Nullable String detail) {
        assertThat(problemDetailOf(response.statusCode(),
                response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(null), response.body(), status))
                .isEqualTo(expected(null, status, detail));
    }

    /**
     * Asserts that the response is a problem detail of the status and returns
     * it, for a detail the test cannot name.
     *
     * @param response the response
     * @param status the expected status
     * @return the problem detail
     * @throws Exception if the body cannot be read
     */
    public static JsonNode problemDetailOf(MockHttpServletResponse response, HttpStatus status) throws Exception {
        return problemDetailOf(response.getStatus(), response.getContentType(), response.getContentAsString(), status);
    }

    private static JsonNode problemDetailOf(int actualStatus, @Nullable String contentType, String body,
            HttpStatus status) {
        assertThat(actualStatus).isEqualTo(status.value());
        assertThat(contentType).isNotNull()
                .satisfies(actual -> assertThat(
                        MediaType.parseMediaType(actual).equalsTypeAndSubtype(MediaType.APPLICATION_PROBLEM_JSON))
                        .isTrue());
        val problem = MAPPER.readTree(body);
        assertThatObject(problem).satisfies(actual -> {
            assertThat(actual.path("title").asString()).isEqualTo(status.getReasonPhrase());
            assertThat(actual.path("status").asInt()).isEqualTo(status.value());
        });
        return problem;
    }

    private static JsonNode expected(@Nullable String type, HttpStatus status, @Nullable String detail) {
        val expected = MAPPER.createObjectNode();
        if (type != null) {
            expected.put("type", type);
        }
        expected.put("title", status.getReasonPhrase()).put("status", status.value());
        if (detail != null) {
            expected.put("detail", detail);
        }
        return expected;
    }
}
