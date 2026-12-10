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

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.firewall.RequestRejectedException;

import io.sapl.node.http.ProblemResponses;
import lombok.val;

@DisplayName("Requests the firewall of the node rejects")
class SecurityConfigurationRequestRejectedTests {

    private static MockHttpServletResponse reject(String path) throws Exception {
        val response = new MockHttpServletResponse();
        new SecurityConfiguration(null, null, null).pdpBypassRequestRejectedHandler()
                .handle(new MockHttpServletRequest("POST", path), response, new RequestRejectedException("rejected"));
        return response;
    }

    @Test
    @DisplayName("a rejected request is answered with a problem detail of 400")
    void whenRequestRejectedThenProblemDetailOfBadRequest() throws Exception {
        assertProblemDetail(reject("/api/attributes/volatile/read"), HttpStatus.BAD_REQUEST,
                SecurityConfiguration.ERROR_BAD_REQUEST);
    }

    @Test
    @DisplayName("a rejected request to the OpenID Authorization API is answered as its specification says, without a problem detail")
    void whenRequestToOpenIdAuthorizationApiRejectedThenNoProblemDetail() throws Exception {
        val response = reject(ProblemResponses.OPENID_AUTHORIZATION_API + "/evaluation");

        assertThat(response).satisfies(actual -> {
            assertThat(actual.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST.value());
            assertThat(actual.getErrorMessage()).isEqualTo(SecurityConfiguration.ERROR_BAD_REQUEST);
            assertThat(actual.getContentAsString()).isEmpty();
        });
    }
}
