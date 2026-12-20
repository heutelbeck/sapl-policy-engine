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

import static java.net.URI.create;
import static java.net.http.HttpClient.Version.HTTP_2;
import static java.net.http.HttpResponse.BodyHandlers.discarding;
import static java.time.Duration.ofSeconds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;

import lombok.val;

@DirtiesContext
@DisplayName("SAPL Node with HTTP/2 enabled")
@SpringBootTest(webEnvironment = RANDOM_PORT, properties = { "server.http2.enabled=true", "server.ssl.enabled=false",
        "sapl.pdp.rsocket.enabled=false", "io.sapl.pdp.embedded.config-path=src/test/resources/it/policies/single-pdp",
        "io.sapl.pdp.embedded.policies-path=src/test/resources/it/policies/single-pdp" })
class Http2Tests {

    @Test
    @Timeout(10)
    @DisplayName("The node answers a cleartext HTTP/2 request without falling back to HTTP/1.1")
    void whenHttp2IsEnabledThenNodeAnswersOverHttp2(@LocalServerPort int port)
            throws IOException, InterruptedException {
        val uri     = create("http://localhost:%s/".formatted(port));
        val request = HttpRequest.newBuilder(uri).timeout(ofSeconds(5)).build();

        try (val client = HttpClient.newBuilder().version(HTTP_2).build()) {
            val response = client.send(request, discarding());

            assertThat(response).returns(200, HttpResponse::statusCode).returns(HTTP_2, HttpResponse::version);
        }
    }
}
