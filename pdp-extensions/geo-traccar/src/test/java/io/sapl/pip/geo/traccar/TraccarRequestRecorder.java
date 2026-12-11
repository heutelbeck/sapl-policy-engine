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
package io.sapl.pip.geo.traccar;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import lombok.val;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A server in the place of a Traccar server. It answers every request with
 * the same JSON and records what it was asked: the method, the path with the
 * query, and the header {@code Authorization}.
 */
final class TraccarRequestRecorder implements AutoCloseable {

    private static final String RECORD = "%s %s | %s";

    private final HttpServer   server;
    private final byte[]       answer;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    TraccarRequestRecorder(String answer) throws IOException {
        this.answer = answer.getBytes(StandardCharsets.UTF_8);
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::recordAndAnswer);
        server.start();
    }

    static String request(String method, String pathAndQuery, String authorization) {
        return RECORD.formatted(method, pathAndQuery, authorization);
    }

    String baseUrl() {
        return "http://127.0.0.1:%d".formatted(server.getAddress().getPort());
    }

    List<String> requests() {
        return List.copyOf(requests);
    }

    private void recordAndAnswer(HttpExchange exchange) throws IOException {
        requests.add(request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                exchange.getRequestHeaders().getFirst("Authorization")));
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, answer.length);
        try (val body = exchange.getResponseBody()) {
            body.write(answer);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }

}
