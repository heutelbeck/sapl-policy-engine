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
package io.sapl.node.cli.commands;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import javax.net.ssl.SSLContext;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

import io.sapl.api.test.tls.TestTlsMaterial;

import lombok.val;

final class AttributeApiStub implements AutoCloseable {
    record ApiRequest(String method, URI uri, Headers headers, String body) {}

    private final HttpServer       apiServer;
    private final String           scheme;
    private final List<ApiRequest> requests     = new CopyOnWriteArrayList<>();
    private volatile int           status       = 200;
    private volatile String        responseBody = "";
    private volatile String        contentType;
    private volatile boolean       brokenOff;

    AttributeApiStub() throws IOException {
        this(HttpServer.create(new InetSocketAddress("localhost", 0), 0), "http");
    }

    /**
     * An Attribute API that answers over TLS with the certificate of the given
     * material, which no client trusts that was not given it.
     */
    static AttributeApiStub withTls(TestTlsMaterial tls) throws IOException, GeneralSecurityException {
        val sslContext = SSLContext.getInstance("TLS");
        sslContext.init(tls.keyManagerFactory().getKeyManagers(), null, null);
        val server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
        return new AttributeApiStub(server, "https");
    }

    private AttributeApiStub(HttpServer server, String scheme) {
        this.apiServer = server;
        this.scheme    = scheme;
        apiServer.createContext("/", httpContext -> {
            val body = new String(httpContext.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new ApiRequest(httpContext.getRequestMethod(), httpContext.getRequestURI(),
                    httpContext.getRequestHeaders(), body));

            val bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            if (contentType != null) {
                httpContext.getResponseHeaders().set("Content-Type", contentType);
            }
            if (brokenOff) {
                // Announces twice the length it sends, so the client sees the connection end early.
                httpContext.sendResponseHeaders(status, bytes.length * 2L);
                httpContext.getResponseBody().write(bytes);
                httpContext.close();
                return;
            }
            httpContext.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);

            if (bytes.length > 0) {
                httpContext.getResponseBody().write(bytes);
            }
            httpContext.close();
        });
        apiServer.start();
    }

    String url() {
        return scheme + "://localhost:" + apiServer.getAddress().getPort();
    }

    void respondWith(int status, String body) {
        this.status       = status;
        this.responseBody = body;
        this.contentType  = null;
    }

    /**
     * Answers with a problem detail of RFC 9457, as the node refuses a request.
     */
    void respondWithProblem(int status, String problem) {
        respondWith(status, problem);
        this.contentType = "application/problem+json";
    }

    /**
     * Answers with the start of the body and then ends the connection, as a node
     * does that goes down while it answers.
     */
    void respondWithBrokenOffBody(int status, String bodyStart) {
        respondWith(status, bodyStart);
        this.brokenOff = true;
    }

    ApiRequest lastRequest() {
        return requests.getLast();
    }

    List<ApiRequest> requests() {
        return List.copyOf(requests);
    }

    @Override
    public void close() {
        apiServer.stop(0);
    }
}
