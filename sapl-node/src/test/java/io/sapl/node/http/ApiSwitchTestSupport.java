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
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;

import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import lombok.val;

/**
 * A node on a random port without authentication, and the requests of its
 * APIs.
 */
abstract class ApiSwitchTestSupport {

    static final String ATTRIBUTE_PATH  = "/api/attributes/write";
    static final String AUTHZEN_PATH    = "/access/v1/evaluation";
    static final String DECIDE_ONCE     = "/api/pdp/decide-once";
    static final String API_DOCS        = "/v3/api-docs";
    static final String ATTRIBUTE_VALUE = """
            { "operations": [{ "name": "test.value", "value": 1 }] }""";
    static final String SUBSCRIPTION    = """
            { "subject": "alice", "action": "read", "resource": "file" }""";
    static final String EVALUATION      = """
            { "subject": { "type": "user", "id": "alice" }, "action": { "name": "read" },
              "resource": { "type": "file", "id": "1" } }""";

    @TempDir
    static Path pdpDirectory;

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    int status(String method, String path, String body) throws IOException, InterruptedException {
        return send(method, path, body).statusCode();
    }

    String body(String path) throws IOException, InterruptedException {
        return send("GET", path, null).body();
    }

    private HttpResponse<String> send(String method, String path, String body)
            throws IOException, InterruptedException {
        val publisher = body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body);
        // The node answers for a path it does not offer without reading the body
        // and then closes the connection. A client that is still sending the
        // body then loses the answer, so this one waits for the answer first.
        val request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json").expectContinue(body != null).method(method, publisher)
                .build();
        try (val client = HttpClient.newHttpClient()) {
            return client.send(request, BodyHandlers.ofString());
        }
    }
}
