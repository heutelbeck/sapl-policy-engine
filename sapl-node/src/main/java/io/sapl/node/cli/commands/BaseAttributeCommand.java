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
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Serial;
import java.io.UncheckedIOException;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Function;

import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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

    static final String ERROR_LINE        = "Error: %s";
    static final String ERROR_NO_VALUE    = "The address has no value.";
    static final String ERROR_REJECTED    = "The Attribute API answered %d: %s";
    static final String ERROR_UNREACHABLE = "The node at %s cannot be reached. Run with -v for the cause.";
    static final String WARN_PENDING      = "Warning: The database of the attribute repository cannot be reached. The change takes effect once it is back.";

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
     * Sends a request and tells the outcome.
     *
     * @param operation the operation, such as {@code read}
     * @param body the body of the request
     * @return the answer of the Attribute API
     */
    ResponseEntity<String> send(String operation, String body) {
        return exchange(operation, body, response -> response.toEntity(String.class));
    }

    /**
     * Sends a request with a JSON object as body.
     *
     * @param operation the operation, such as {@code read}
     * @param body the body of the request
     * @return the answer of the Attribute API
     */
    ResponseEntity<String> send(String operation, ObjectValue body) {
        return send(operation, ValueJsonMarshaller.toJsonString(body));
    }

    /**
     * Streams a successful attribute list to the command output. Rejected
     * requests use the regular error handling and leave the output untouched.
     */
    int printList(ObjectValue body, FileMixin output) {
        return exchange("list", ValueJsonMarshaller.toJsonString(body), response -> {
            if (response.statusCode().is2xxSuccessful()) {
                return Mono.fromCallable(() -> {
                    warnIfPending(response.statusCode().value());
                    streamResponse(response, output);
                    return 0;
                }).subscribeOn(Schedulers.boundedElastic());
            }
            return response.toEntity(String.class).map(answer -> outcome(answer, ignored -> {}));
        });
    }

    private <T> T exchange(String operation, String body, Function<ClientResponse, Mono<T>> responseHandler) {
        val nodeUrl = resolvedURL();
        try {
            return Objects.requireNonNull(webClient.post().uri(nodeUrl + "/api/attributes/" + operation)
                    .headers(authHeaders()).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                    .exchangeToMono(responseHandler).block());
        } catch (WebClientRequestException e) {
            throw new NodeUnreachableException(ERROR_UNREACHABLE.formatted(nodeUrl), e);
        }
    }

    private static void streamResponse(ClientResponse response, FileMixin output) {
        val charset = response.headers().contentType().map(MediaType::getCharset).orElse(StandardCharsets.UTF_8);
        val buffers = response.bodyToFlux(DataBuffer.class).doOnDiscard(DataBuffer.class, DataBufferUtils::release);
        try (val reader = new InputStreamReader(DataBufferUtils.subscriberInputStream(buffers, 8), charset)) {
            if (output.file == null) {
                printResponse(reader, output);
            } else {
                writeCompletedResponse(reader, output);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void writeCompletedResponse(Reader reader, FileMixin output) throws IOException {
        // Leave an existing file intact if the response is interrupted.
        val temporaryFile = Files.createTempFile("sapl-attributes-", ".json");
        try {
            try (val writer = Files.newBufferedWriter(temporaryFile)) {
                reader.transferTo(writer);
            }
            try (val completeResponse = Files.newBufferedReader(temporaryFile)) {
                printResponse(completeResponse, output);
            }
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    private static void printResponse(Reader reader, FileMixin output) throws IOException {
        val writer = output.getFileWriter();
        reader.transferTo(writer);
        writer.println();
    }

    /**
     * Tells the outcome of an answer: its body on success, the reason the API
     * gives otherwise. A change the repository accepted but still holds for its
     * database is a success with a warning, which {@code -q} leaves out.
     *
     * @param response the answer of the Attribute API
     * @param success what to do with the body of a successful answer
     * @return 0 on success, 1 otherwise
     */
    int outcome(ResponseEntity<String> response, Consumer<String> success) {
        val body = Objects.requireNonNullElse(response.getBody(), "");
        if (response.getStatusCode().is2xxSuccessful()) {
            warnIfPending(response.getStatusCode().value());
            success.accept(body);
            return 0;
        }
        spec.commandLine().getErr()
                .println(ERROR_LINE.formatted(ERROR_REJECTED.formatted(response.getStatusCode().value(), body)));
        return 1;
    }

    private void warnIfPending(int status) {
        if (status == HttpURLConnection.HTTP_ACCEPTED && !quiet()) {
            spec.commandLine().getErr().println(WARN_PENDING);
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
     * Prints the body of an answer to the output of the command.
     *
     * @param output where the command writes
     * @param answer the body of the answer
     */
    static void print(FileMixin output, String answer) {
        try {
            output.getFileWriter().println(answer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
