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

import static io.sapl.node.http.ProblemDetailAssertions.assertProblemDetail;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.WebProperties;
import org.springframework.boot.webmvc.error.DefaultErrorAttributes;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.RequestDispatcher;
import lombok.val;

@DisplayName("ProblemDetailErrorController")
class ProblemDetailErrorControllerTests {

    private static final String INTERNAL = "connection to 10.0.0.7 refused";

    private final ProblemDetailErrorController controller = new ProblemDetailErrorController(
            new DefaultErrorAttributes(), new WebProperties(), List.of());

    @Test
    @DisplayName("an uncaught exception is answered with a fixed detail that never carries its message")
    void whenUncaughtExceptionThenFixedDetailWithoutItsMessage() {
        val answer = controller.error(failedRequest());

        assertThat(answer).satisfies(actual -> {
            assertThat(actual.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(actual.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
            assertThat(actual.getBody()).containsExactlyInAnyOrderEntriesOf(Map.of("title",
                    HttpStatus.INTERNAL_SERVER_ERROR.getReasonPhrase(), "status",
                    HttpStatus.INTERNAL_SERVER_ERROR.value(), "detail", ProblemDetailErrorController.ERROR_UNEXPECTED));
        });
    }

    @Test
    @DisplayName("an uncaught exception asked for by a browser is answered with the same problem detail")
    void whenUncaughtExceptionForBrowserThenFixedDetailWithoutItsMessage() throws Exception {
        val request = failedRequest();
        request.addHeader("Accept", MediaType.TEXT_HTML_VALUE);
        val response = new MockHttpServletResponse();

        assertThat(controller.errorHtml(request, response)).isNull();
        assertProblemDetail(response, HttpStatus.INTERNAL_SERVER_ERROR, ProblemDetailErrorController.ERROR_UNEXPECTED);
    }

    private static MockHttpServletRequest failedRequest() {
        val request = new MockHttpServletRequest("GET", "/error");
        request.setAttribute(RequestDispatcher.ERROR_STATUS_CODE, 500);
        request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/api/attributes/volatile/read");
        request.setAttribute(RequestDispatcher.ERROR_EXCEPTION, new IllegalStateException(INTERNAL));
        request.setAttribute(RequestDispatcher.ERROR_MESSAGE, INTERNAL);
        return request;
    }
}
