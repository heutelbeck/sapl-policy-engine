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
import java.io.Serial;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;

import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.node.cli.SaplNodeCli;
import io.sapl.node.cli.options.RemoteConnectionOptions;
import io.sapl.node.cli.support.PdpSetup;
import lombok.val;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;

/**
 * Sends one request to the Attribute API of a running SAPL node. Every request
 * is a POST with a JSON body to {@code /api/attributes/<operation>}.
 */
@Command(exitCodeListHeading = "%nExit codes:%n", exitCodeList = { "0:The request succeeded.",
        "1:A file could not be read, the node could not be reached, or the Attribute API rejected the request or found no value.",
        "2:The command line is invalid." })
public abstract class BaseAttributeCommand implements Callable<Integer> {

    static final String ERROR_ANSWER_INCOMPLETE = "The answer of the node at %s did not arrive whole. Run with -v for the cause.";
    static final String ERROR_LINE              = "Error: %s";
    static final String ERROR_NO_VALUE          = "The address has no value.";
    static final String ERROR_REJECTED          = "The Attribute API answered %d: %s";
    static final String ERROR_UNREACHABLE       = "The node at %s cannot be reached. Run with -v for the cause.";
    static final String WARN_PENDING            = "Warning: The database of the attribute repository cannot be reached. The change takes effect once it is back.";

    // How many parts of an answer may arrive before the output takes them.
    private static final int PARTS_IN_FLIGHT = 8;

    private static final String DEFAULT_URL = "http://localhost:8080";

    Function<String, String> environment = System::getenv;

    @Spec
    CommandSpec spec;

    @Option(names = "--url", description = "The URL of the node. Defaults to SAPL_URL, else to http://localhost:8080.")
    String url;

    @ArgGroup(exclusive = true)
    RemoteConnectionOptions.AuthOptions auth;

    final WebClient webClient = WebClient.builder()
            .clientConnector(new ReactorClientHttpConnector(HttpClient.create().protocol(HttpProtocol.HTTP11))).build();

    /**
     * Sends a request and tells the outcome. The body of a successful answer
     * goes to the output as it arrives, so its size is not limited. Without an
     * output it is not read. A change the repository accepted but still holds
     * for its database is a success with a warning, which {@code -q} leaves
     * out. The reason of a rejected request goes to {@link #rejected}.
     *
     * @param operation the operation, such as {@code read}
     * @param body the body of the request
     * @param output where the body of a successful answer goes, or
     * {@code null} if it is not needed
     * @return 0 on success, else what {@link #rejected} returns
     */
    int send(String operation, String body, @Nullable FileMixin output) {
        val nodeUrl = resolvedURL();
        try {
            return Objects.requireNonNull(webClient.post().uri(nodeUrl + "/api/attributes/" + operation)
                    .headers(authHeaders()).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                    .exchangeToMono(response -> outcome(nodeUrl, response, output)).block());
        } catch (WebClientRequestException e) {
            throw new NodeUnreachableException(ERROR_UNREACHABLE.formatted(nodeUrl), e);
        }
    }

    /**
     * Sends a request with a JSON object as body.
     *
     * @param operation the operation, such as {@code read}
     * @param body the body of the request
     * @param output where the body of a successful answer goes, or
     * {@code null} if it is not needed
     * @return 0 on success, else what {@link #rejected} returns
     */
    int send(String operation, ObjectValue body, @Nullable FileMixin output) {
        return send(operation, ValueJsonMarshaller.toJsonString(body), output);
    }

    /**
     * Tells a request the Attribute API rejected: prints the reason it gives.
     *
     * @param status the HTTP status of the answer
     * @param reason the body of the answer
     * @return 1
     */
    int rejected(int status, String reason) {
        spec.commandLine().getErr().println(ERROR_LINE.formatted(ERROR_REJECTED.formatted(status, reason)));
        return 1;
    }

    private Mono<Integer> outcome(String nodeUrl, ClientResponse response, @Nullable FileMixin output) {
        val status = response.statusCode().value();
        if (!response.statusCode().is2xxSuccessful()) {
            return response.bodyToMono(String.class).defaultIfEmpty("").map(reason -> rejected(status, reason));
        }
        if (status == HttpURLConnection.HTTP_ACCEPTED && !quiet()) {
            spec.commandLine().getErr().println(WARN_PENDING);
        }
        if (output == null) {
            return response.releaseBody().thenReturn(0);
        }
        // Writing blocks, so it runs off the thread that receives the answer.
        return Mono.fromCallable(() -> {
            write(nodeUrl, response, output);
            return 0;
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private static void write(String nodeUrl, ClientResponse response, FileMixin output) {
        val charset = response.headers().contentType().map(MediaType::getCharset).orElse(StandardCharsets.UTF_8);
        try (val answer = DataBufferUtils.subscriberInputStream(response.bodyToFlux(DataBuffer.class),
                PARTS_IN_FLIGHT)) {
            output.write(answer, charset);
        } catch (IOException | RuntimeException e) {
            throw new IncompleteAnswerException(ERROR_ANSWER_INCOMPLETE.formatted(nodeUrl), e);
        }
    }

    private boolean quiet() {
        return spec.root().userObject() instanceof SaplNodeCli cli && cli.isQuiet();
    }

    /**
     * The request did not reach the node: the connection was refused, timed out
     * or failed its TLS handshake. The message names the node, the cause says
     * why.
     */
    static final class NodeUnreachableException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        NodeUnreachableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * The answer of the node did not arrive whole or could not be written: the
     * connection broke off, or the output failed. The message names the node,
     * the cause says why.
     */
    static final class IncompleteAnswerException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        IncompleteAnswerException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Resolves the URL of the Attribute API: the option, else the environment
     * variable {@code SAPL_URL}, else the default.
     *
     * @return the URL
     */
    String resolvedURL() {
        if (url != null) {
            return url;
        }
        val env = environment.apply("SAPL_URL");
        return env != null ? env : DEFAULT_URL;
    }

    /**
     * Sets the authorization header of the chosen authentication: HTTP Basic for
     * {@code --basic-auth}, Bearer for {@code --token}, else the environment.
     *
     * @return a function that sets the authorization header of a request, which
     * does nothing if no credentials are configured
     */
    Consumer<HttpHeaders> authHeaders() {
        if (auth != null && auth.basicAuth != null) {
            val parsed = PdpSetup.parseBasicAuth(auth.basicAuth);
            return headers -> {
                headers.setBasicAuth(parsed.username(), parsed.password());
                headers.set("X-SAPL-Client", "cli");
            };
        }
        if (auth != null && auth.token != null) {
            return headers -> headers.setBearerAuth(auth.token);
        }
        val envBasicAuth = environment.apply("SAPL_BASIC_AUTH");
        if (envBasicAuth != null) {
            val parsed = PdpSetup.parseBasicAuth(envBasicAuth);
            return headers -> headers.setBasicAuth(parsed.username(), parsed.password());
        }
        val envToken = environment.apply("SAPL_BEARER_TOKEN");
        if (envToken != null) {
            return headers -> headers.setBearerAuth(envToken);
        }
        return headers -> {};
    }
}
