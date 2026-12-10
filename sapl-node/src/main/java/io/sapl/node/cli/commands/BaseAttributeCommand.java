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

import static io.sapl.node.http.attributes.AttributeApiController.PROBLEM_TYPE_NO_ATTRIBUTE_REPOSITORY;
import static io.sapl.node.http.attributes.AttributeApiController.PROBLEM_TYPE_NO_VALUE;

import java.io.IOException;
import java.io.Serial;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Function;

import org.jspecify.annotations.Nullable;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;

import io.sapl.api.SaplVersion;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.node.cli.options.RemoteConnectionOptions;
import io.sapl.node.cli.support.PdpSetup;
import io.netty.handler.ssl.util.InsecureTrustManagerFactory;
import lombok.AccessLevel;
import lombok.experimental.StandardException;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import picocli.CommandLine.ArgGroup;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.http.Http11SslContextSpec;
import reactor.netty.http.HttpProtocol;
import reactor.netty.http.client.HttpClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends one request to the Attribute API of a running SAPL node. Every request
 * is a POST with a JSON body to
 * {@code /api/attributes/<attribute repository instance>/<operation>}.
 */
@Slf4j
@Command(exitCodeListHeading = "%nExit codes:%n", exitCodeList = { "0:The request succeeded.",
        "1:A file could not be read, the node could not be reached, or the Attribute API rejected the request or found no value.",
        "2:The command line is invalid." })
public abstract class BaseAttributeCommand implements Callable<Integer> {

    static final String ERROR_ANSWER_INCOMPLETE = "The answer of the node at %s did not arrive whole. Run with -v for the cause.";
    static final String ERROR_HTTP_WITHOUT_TLS  = "Refusing to connect to the node without TLS. Without TLS, attribute values and credentials can be read and changed on the network. Give an https:// URL with --url or SAPL_URL, or accept the risk for a local node with --insecure.";
    static final String ERROR_LINE              = "Error: %s";
    static final String ERROR_NO_ATTRIBUTE_API  = "The node at %s offers no Attribute API.";
    static final String ERROR_NO_INSTANCE       = "The node at %s gives these credentials no attribute repository instance %s. It has none of this name, or their PDP id may not use it.";
    static final String ERROR_NO_VALUE          = "The address has no value.";
    static final String ERROR_REJECTED          = "The Attribute API answered %d: %s";
    static final String ERROR_UNREACHABLE       = "The node at %s cannot be reached. Run with -v for the cause.";

    static final String WARN_INSECURE = "Connecting to the node at {} with --insecure. Without TLS, or with a TLS certificate that is not verified, attribute values and credentials can be read and changed on the network. Use an https URL with a trusted certificate in production.";

    // How many parts of an answer may arrive before the output takes them.
    private static final int PARTS_IN_FLIGHT = 8;

    private static final JsonMapper JSON = JsonMapper.builder().build();

    Function<String, String> environment = System::getenv;

    @Spec
    CommandSpec spec;

    @Option(names = "--url", description = "The URL of the node. Defaults to SAPL_URL, else to https://localhost:8443.")
    String url;

    @Option(names = "--attribute-repository", required = true, description = "The name of the attribute repository instance of the node, such as volatile.")
    String attributeRepository;

    @ArgGroup(exclusive = true)
    RemoteConnectionOptions.AuthOptions auth;

    @Option(names = "--insecure", description = "Accept a connection without TLS and skip TLS certificate verification. Development only")
    boolean insecure;

    /**
     * Sends a request and tells the outcome. The body of a successful answer
     * goes to the output as it arrives, so its size is not limited. Without an
     * output it is not read. The node answers a change with success only
     * once it took effect, else it rejects the change. A rejected request is
     * told on the error output. A URL without TLS is
     * refused, and nothing is sent, unless {@code --insecure} is given.
     *
     * @param operation the operation, such as {@code read}
     * @param body the body of the request
     * @param output where the body of a successful answer goes, or
     * {@code null} if it is not needed
     * @return 0 on success, else 1
     */
    int send(String operation, String body, @Nullable FileMixin output) {
        val nodeUrl = resolvedURL();
        if (!insecure && !PdpSetup.usesTls(nodeUrl)) {
            spec.commandLine().getErr().println(ERROR_LINE.formatted(ERROR_HTTP_WITHOUT_TLS));
            return 1;
        }
        try {
            return Objects.requireNonNull(webClient(nodeUrl).post()
                    .uri(nodeUrl + "/api/attributes/{attributeRepository}/{operation}", attributeRepository, operation)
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
     * @return 0 on success, else 1
     */
    int send(String operation, ObjectValue body, @Nullable FileMixin output) {
        return send(operation, ValueJsonMarshaller.toJsonString(body), output);
    }

    /**
     * A client for one request. With {@code --insecure} it accepts a URL
     * without TLS and any TLS certificate, and warns about it.
     */
    private WebClient webClient(String nodeUrl) {
        var httpClient = HttpClient.create().protocol(HttpProtocol.HTTP11);
        if (insecure) {
            log.warn(WARN_INSECURE, nodeUrl);
            httpClient = httpClient.secure(ssl -> ssl.sslContext(Http11SslContextSpec.forClient()
                    .configure(builder -> builder.trustManager(InsecureTrustManagerFactory.INSTANCE))));
        }
        return WebClient.builder().clientConnector(new ReactorClientHttpConnector(httpClient)).build();
    }

    /**
     * Tells a request the Attribute API rejected. An address without a value,
     * a caller without the attribute repository instance and a node without
     * the Attribute API all answer {@code 404}, which the type of the problem
     * detail tells apart. Any other rejection is told with
     * the detail of its problem detail, else with the reason phrase of its
     * status, never with a body that is no problem detail.
     *
     * @param nodeUrl the URL of the node
     * @param status the HTTP status of the answer
     * @param problem the problem detail of the answer
     * @return 1
     */
    private int rejected(String nodeUrl, int status, Problem problem) {
        final String reason;
        if (PROBLEM_TYPE_NO_VALUE.equals(problem.type())) {
            reason = ERROR_NO_VALUE;
        } else if (PROBLEM_TYPE_NO_ATTRIBUTE_REPOSITORY.equals(problem.type())) {
            reason = ERROR_NO_INSTANCE.formatted(nodeUrl, attributeRepository);
        } else if (status == HttpStatus.NOT_FOUND.value()) {
            reason = ERROR_NO_ATTRIBUTE_API.formatted(nodeUrl);
        } else {
            reason = ERROR_REJECTED.formatted(status,
                    problem.detail() != null ? problem.detail() : reasonPhrase(status));
        }
        spec.commandLine().getErr().println(ERROR_LINE.formatted(reason));
        return 1;
    }

    private static String reasonPhrase(int status) {
        val known = HttpStatus.resolve(status);
        return known != null ? known.getReasonPhrase() : "";
    }

    /**
     * The members of a problem detail of RFC 9457 the CLI reads.
     *
     * @param type the type, or {@code null} for {@code about:blank}
     * @param detail the detail, or {@code null} if there is none
     */
    private record Problem(@Nullable String type, @Nullable String detail) {

        static final Problem NONE = new Problem(null, null);

        static Problem of(ClientResponse response, String body) {
            val isProblem = response.headers().contentType()
                    .filter(MediaType.APPLICATION_PROBLEM_JSON::equalsTypeAndSubtype).isPresent();
            if (!isProblem) {
                return NONE;
            }
            try {
                val problem = JSON.readTree(body);
                return new Problem(text(problem.path("type")), text(problem.path("detail")));
            } catch (JacksonException e) {
                return NONE;
            }
        }

        private static @Nullable String text(JsonNode member) {
            return member.isString() ? member.asString() : null;
        }
    }

    private Mono<Integer> outcome(String nodeUrl, ClientResponse response, @Nullable FileMixin output) {
        val status = response.statusCode().value();
        if (!response.statusCode().is2xxSuccessful()) {
            return response.bodyToMono(String.class).defaultIfEmpty("")
                    .map(body -> rejected(nodeUrl, status, Problem.of(response, body)));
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

    /**
     * The request did not reach the node: the connection was refused, timed out
     * or failed its TLS handshake. The message names the node, the cause says
     * why.
     */
    @StandardException(access = AccessLevel.PACKAGE)
    static final class NodeUnreachableException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;
    }

    /**
     * The answer of the node did not arrive whole or could not be written: the
     * connection broke off, or the output failed. The message names the node,
     * the cause says why.
     */
    @StandardException(access = AccessLevel.PACKAGE)
    static final class IncompleteAnswerException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = SaplVersion.VERSION_UID;
    }

    /**
     * Resolves the URL of the Attribute API: the option, else the environment
     * variable {@code SAPL_URL}, else the default.
     *
     * @return the URL
     */
    String resolvedURL() {
        return PdpSetup.resolveUrl(url, environment.apply("SAPL_URL"), PdpSetup.DEFAULT_HTTP_URL);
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
