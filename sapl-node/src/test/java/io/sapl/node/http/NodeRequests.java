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

import org.jspecify.annotations.Nullable;

import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * Sends requests to a node that runs on a local port, as a client over the
 * network does.
 */
@UtilityClass
public class NodeRequests {

    /**
     * Sends a request and waits for the answer.
     *
     * @param port the port of the node
     * @param method the HTTP method
     * @param path the path
     * @param body the JSON body, or {@code null} for none
     * @param headers further headers as pairs of name and value
     * @return the answer
     * @throws IOException if the node cannot be reached
     * @throws InterruptedException if the wait is interrupted
     */
    public static HttpResponse<String> send(int port, String method, String path, @Nullable String body,
            String... headers) throws IOException, InterruptedException {
        val publisher = body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body);
        // The node answers for a path it does not offer without reading the body
        // and then closes the connection. A client that is still sending the
        // body then loses the answer, so this one waits for the answer first.
        val builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json").expectContinue(body != null).method(method, publisher);
        if (headers.length > 0) {
            builder.headers(headers);
        }
        try (val client = HttpClient.newHttpClient()) {
            return client.send(builder.build(), BodyHandlers.ofString());
        }
    }
}
