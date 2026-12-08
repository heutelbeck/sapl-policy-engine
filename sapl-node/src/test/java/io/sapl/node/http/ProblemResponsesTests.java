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
import static io.sapl.node.http.ProblemResponses.sendProblem;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import lombok.val;

@DisplayName("Problem details of refused requests")
class ProblemResponsesTests {

    private static final String DETAIL = "Request rate limit reached.";
    private static final String PATH   = "/api/pdp/decide-once";

    private static MockHttpServletResponse sendTo(String path, String detail) throws Exception {
        val response = new MockHttpServletResponse();
        sendProblem(new MockHttpServletRequest("POST", path), response, HttpStatus.TOO_MANY_REQUESTS.value(), detail);
        return response;
    }

    @Test
    @DisplayName("a refused request gets a problem detail with title, status and the fixed sentence")
    void whenRequestRefusedThenProblemDetailWithFixedSentence() throws Exception {
        assertProblemDetail(sendTo(PATH, DETAIL), HttpStatus.TOO_MANY_REQUESTS, DETAIL);
    }

    @Test
    @DisplayName("a refusal whose status says all has a problem detail without a detail member")
    void whenNoDetailThenProblemDetailWithoutDetailMember() throws Exception {
        assertProblemDetail(sendTo(PATH, null), HttpStatus.TOO_MANY_REQUESTS, null);
    }

    @Test
    @DisplayName("a refused request to the OpenID Authorization API is answered as its specification says, without a problem detail")
    void whenOpenIdAuthorizationApiThenAnsweredWithoutProblemDetail() throws Exception {
        val response = sendTo(ProblemResponses.OPENID_AUTHORIZATION_API + "/evaluation", DETAIL);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
            assertThat(actual.getErrorMessage()).isEqualTo(DETAIL);
            assertThat(actual.getContentAsString()).isEmpty();
        });
    }

    @Test
    @DisplayName("a response already sent is left as it is")
    void whenResponseCommittedThenLeftAsItIs() throws Exception {
        val response = new MockHttpServletResponse();
        response.setStatus(HttpStatus.OK.value());
        response.setCommitted(true);

        sendProblem(new MockHttpServletRequest("POST", PATH), response, HttpStatus.TOO_MANY_REQUESTS.value(), DETAIL);

        assertThat(response).satisfies(actual -> {
            assertThat(actual.getStatus()).isEqualTo(HttpStatus.OK.value());
            assertThat(actual.getContentAsString()).isEmpty();
        });
    }
}
