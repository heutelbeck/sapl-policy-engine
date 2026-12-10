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

import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_ANSWER_INCOMPLETE;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_HTTP_WITHOUT_TLS;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_LINE;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_NO_ATTRIBUTE_API;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_NO_INSTANCE;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_NO_VALUE;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_REJECTED;
import static io.sapl.node.cli.commands.BaseAttributeCommand.ERROR_UNREACHABLE;
import static io.sapl.node.cli.commands.WriteAttributeCommand.ERROR_FILE_AND_VALUE;
import static io.sapl.node.cli.commands.WriteAttributeCommand.ERROR_FILE_NOT_JSON;
import static io.sapl.node.cli.commands.WriteAttributeCommand.ERROR_FILE_UNREADABLE;
import static io.sapl.node.cli.commands.WriteAttributeCommand.ERROR_NOTHING_TO_WRITE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;

import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.test.tls.TestTlsMaterial;
import io.sapl.node.http.attributes.AttributeApiController;
import lombok.val;
import picocli.CommandLine;

@DisplayName("attribute commands")
class AttributeCommandsTests {

    private static final int    ERROR       = 1;
    private static final String REJECTION   = "The member 'surplus' is unknown here.";
    private static final int    USAGE_ERROR = 2;

    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();
    private AttributeApiStub   api;

    @BeforeEach
    void setUp() throws IOException {
        api = new AttributeApiStub();
    }

    @AfterEach
    void tearDown() {
        api.close();
    }

    @Nested
    @DisplayName("read")
    class Read {

        @Test
        @DisplayName("sends the address as JSON, numbers with every digit, and prints the bare value")
        void whenReadThenAddressSentAndValuePrinted() {
            api.respondWith(200, "{\"level\":3}");

            assertThat(run(new ReadAttributeCommand(), "--entity", "{\"id\":0.10000000000000000000001}", "--name",
                    "user.role", "--arguments", "[42, \"eu\"]")).isZero();
            assertThat(api).satisfies(actual -> {
                assertThat(actual.lastRequest().method()).isEqualTo("POST");
                assertThat(actual.lastRequest().uri()).hasToString("/api/attributes/volatile/read");
            });
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("""
                    {"entity":{"id":0.10000000000000000000001},"name":"user.role","arguments":[42,"eu"]}"""));
            assertThat(out.toString().strip()).isEqualTo("{\"level\":3}");
        }

        @Test
        @DisplayName("an address without entity is an environment attribute, the entity null is sent as null")
        void whenEntityMissingThenNoEntitySentAndNullIsSent() {
            api.respondWith(200, "1");

            run(new ReadAttributeCommand(), "--name", "time.zone");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("{\"name\":\"time.zone\"}"));
            run(new ReadAttributeCommand(), "--entity", "null", "--name", "time.zone");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("{\"entity\":null,\"name\":\"time.zone\"}"));
        }

        @Test
        @DisplayName("a node that gives the caller no attribute repository instance under the name exits with 1 and names the instance")
        void whenNoInstanceThenExitOne() {
            api.respondWithProblem(404, """
                    {"type": "%s", "title": "Not Found", "status": 404}"""
                    .formatted(AttributeApiController.PROBLEM_TYPE_NO_ATTRIBUTE_REPOSITORY));

            assertThat(run(new ReadAttributeCommand(), "--name", "time.zone")).isOne();
            assertThat(err.toString().strip())
                    .isEqualTo(ERROR_LINE.formatted(ERROR_NO_INSTANCE.formatted(api.url(), "volatile")));
        }

        @Test
        @DisplayName("a command without the name of the attribute repository instance is an invalid command line, and nothing is sent")
        void whenNoInstanceNamedThenInvalidCommandLine() {
            val cli = new CommandLine(new ReadAttributeCommand());
            cli.setOut(new PrintWriter(out, true));
            cli.setErr(new PrintWriter(err, true));

            assertThat(cli.execute("--url", api.url(), "--insecure", "--name", "time.zone")).isEqualTo(2);
            assertThat(api.requests()).isEmpty();
        }

        @Test
        @DisplayName("an address without a value exits with 1 and says so")
        void whenNoValueThenExitOne() {
            api.respondWithProblem(404, """
                    {"type": "%s", "title": "Not Found", "status": 404}"""
                    .formatted(AttributeApiController.PROBLEM_TYPE_NO_VALUE));

            assertThat(run(new ReadAttributeCommand(), "--name", "time.zone")).isOne();
            assertThat(err.toString().strip()).isEqualTo(ERROR_LINE.formatted(ERROR_NO_VALUE));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("io.sapl.node.cli.commands.AttributeCommandsTests#notFoundWithoutTypeOfNoValue")
        @DisplayName("a 404 that does not say there is no value means the node offers no Attribute API there")
        void whenNotFoundWithoutTypeOfNoValueThenNoAttributeApi(String answer, String body, boolean problem) {
            respond(404, body, problem);

            assertThat(run(new ReadAttributeCommand(), "--name", "time.zone")).isOne();
            assertThat(err.toString().strip())
                    .isEqualTo(ERROR_LINE.formatted(ERROR_NO_ATTRIBUTE_API.formatted(api.url())));
        }
    }

    @Nested
    @DisplayName("write")
    class Write {

        @Test
        @DisplayName("sends one write operation built from the options")
        void whenOptionsThenOneWriteOperationSent() {
            api.respondWith(204, "");

            assertThat(run(new WriteAttributeCommand(), "--entity", "\"alice\"", "--name", "user.role", "--arguments",
                    "[1]", "--value", "{\"level\":1.50}", "--ttl", "60")).isZero();
            assertThat(api.lastRequest().uri()).hasToString("/api/attributes/volatile/write");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(
                    json("""
                            {"operations":[{"entity":"alice","name":"user.role","arguments":[1],"value":{"level":1.50},"ttl":60}]}"""));
        }

        @Test
        @DisplayName("without a time to live the value stays")
        void whenNoTtlThenNoTtlSent() {
            api.respondWith(204, "");

            run(new WriteAttributeCommand(), "--name", "user.role", "--value", "true");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("""
                    {"operations":[{"name":"user.role","value":true}]}"""));
        }

        @Test
        @DisplayName("sends the operations of a file as they are written")
        void whenFileThenItsOperationsSent(@TempDir Path dir) throws IOException {
            api.respondWith(204, "");
            val file = dir.resolve("operations.json");
            Files.writeString(file, """
                    {"operations": [{"name": "user.role", "value": 1.000}, {"op": "delete", "name": "time.zone"}]}""");

            assertThat(run(new WriteAttributeCommand(), "-f", file.toString())).isZero();
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json(Files.readString(file)));
        }

        @Test
        @DisplayName("a file that is no JSON is an error and nothing is sent")
        void whenFileNoJsonThenError(@TempDir Path dir) throws IOException {
            val file = dir.resolve("operations.json");
            Files.writeString(file, "{\"operations\": [");

            assertThat(run(new WriteAttributeCommand(), "-f", file.toString())).isEqualTo(ERROR);
            assertThat(err.toString()).contains(ERROR_FILE_NOT_JSON.formatted(file, ""));
            assertThat(api.requests()).isEmpty();
        }

        @Test
        @DisplayName("a file that cannot be read is an error and nothing is sent")
        void whenFileMissingThenError(@TempDir Path dir) {
            val file = dir.resolve("missing.json");

            assertThat(run(new WriteAttributeCommand(), "-f", file.toString())).isEqualTo(ERROR);
            assertThat(err.toString()).contains(ERROR_FILE_UNREADABLE.formatted(file));
            assertThat(api.requests()).isEmpty();
        }

        @Test
        @DisplayName("a file and a single value together are a usage error that says so")
        void whenFileAndOptionsThenUsageError(@TempDir Path dir) {
            assertThat(run(new WriteAttributeCommand(), "-f", dir.resolve("x.json").toString(), "--name", "user.role",
                    "--value", "1")).isEqualTo(USAGE_ERROR);
            assertThat(err.toString()).contains(ERROR_FILE_AND_VALUE);
            assertThat(api.requests()).isEmpty();
        }

        @Test
        @DisplayName("neither a file nor a value is a usage error that says what is missing")
        void whenNothingToWriteThenUsageError() {
            assertThat(run(new WriteAttributeCommand())).isEqualTo(USAGE_ERROR);
            assertThat(err.toString()).contains(ERROR_NOTHING_TO_WRITE);
            assertThat(api.requests()).isEmpty();
        }
    }

    @Nested
    @DisplayName("delete")
    class Delete {

        @Test
        @DisplayName("sends the address to delete")
        void whenDeleteThenAddressSent() {
            api.respondWith(204, "");

            assertThat(run(new DeleteAttributeCommand(), "--entity", "\"alice\"", "--name", "user.role")).isZero();
            assertThat(api.lastRequest().uri()).hasToString("/api/attributes/volatile/delete");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("""
                    {"addresses":[{"entity":"alice","name":"user.role"}]}"""));
        }
    }

    @Nested
    @DisplayName("list and count")
    class ListAndCount {

        @Test
        @DisplayName("a list sends the filter and the page and prints the answer")
        void whenListThenFilterAndPageSentAndAnswerPrinted() {
            api.respondWith(200, "[]");

            assertThat(run(new ListAttributeCommand(), "--filter", "{\"library\":\"user\",\"environment\":true}",
                    "--limit", "10", "--offset", "20")).isZero();
            assertThat(api.lastRequest().uri()).hasToString("/api/attributes/volatile/list");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("""
                    {"filter":{"library":"user","environment":true},"limit":10,"offset":20}"""));
            assertThat(out.toString().strip()).isEqualTo("[]");
        }

        @Test
        @DisplayName("a list and a count without options take all values")
        void whenNoOptionsThenEmptyRequest() {
            api.respondWith(200, "7");

            run(new ListAttributeCommand());
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("{}"));
            assertThat(run(new CountAttributeCommand())).isZero();
            assertThat(api.lastRequest().uri()).hasToString("/api/attributes/volatile/count");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("{}"));
            assertThat(out.toString().strip()).endsWith("7");
        }

        @Test
        @DisplayName("a count sends the filter")
        void whenCountThenFilterSent() {
            api.respondWith(200, "2");

            run(new CountAttributeCommand(), "--filter", "{\"name\":\"user.role\"}");
            assertThat(bodyOf(api.lastRequest())).isEqualTo(json("{\"filter\":{\"name\":\"user.role\"}}"));
        }
    }

    @Nested
    @DisplayName("answers larger than a buffer")
    class LargeAnswers {

        // Larger than the 256 KiB a WebClient buffers by default, with characters of
        // two and three bytes in UTF-8 that parts of the answer may cut apart.
        private static final String LARGE_ANSWER = "\"" + "a\u00e4\u20ac".repeat(100 * 1024) + "\"";

        static Stream<Arguments> printingCommands() {
            return Stream.of(
                    arguments("read", (Supplier<Callable<Integer>>) ReadAttributeCommand::new,
                            List.of("--name", "user.role")),
                    arguments("list", (Supplier<Callable<Integer>>) ListAttributeCommand::new, List.<String>of()),
                    arguments("count", (Supplier<Callable<Integer>>) CountAttributeCommand::new, List.<String>of()));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("printingCommands")
        @DisplayName("a large answer is printed whole")
        void whenAnswerIsLargeThenItIsPrintedWhole(String description, Supplier<Callable<Integer>> command,
                List<String> arguments) {
            api.respondWith(200, LARGE_ANSWER);

            assertThat(run(command.get(), arguments.toArray(String[]::new))).isZero();
            assertThat(out.toString().strip()).isEqualTo(LARGE_ANSWER);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("printingCommands")
        @DisplayName("a large answer is written whole to the output file")
        void whenAnswerIsLargeThenItIsWrittenWholeToTheFile(String description, Supplier<Callable<Integer>> command,
                List<String> arguments, @TempDir Path dir) throws IOException {
            api.respondWith(200, LARGE_ANSWER);
            val file = dir.resolve("answer.json");

            assertThat(run(command.get(), withOutput(arguments, file))).isZero();
            assertThat(Files.readString(file).strip()).isEqualTo(LARGE_ANSWER);
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("printingCommands")
        @DisplayName("an answer the node breaks off is an error")
        void whenAnswerIsBrokenOffThenError(String description, Supplier<Callable<Integer>> command,
                List<String> arguments) {
            api.respondWithBrokenOffBody(200, LARGE_ANSWER);
            val url = api.url();

            assertThat(run(command.get(), arguments.toArray(String[]::new))).isEqualTo(ERROR);
            assertThat(err.toString()).contains(ERROR_ANSWER_INCOMPLETE.formatted(url));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("printingCommands")
        @DisplayName("an answer the node breaks off keeps the output file as it was and leaves nothing behind")
        void whenAnswerIsBrokenOffThenOutputFileUnchanged(String description, Supplier<Callable<Integer>> command,
                List<String> arguments, @TempDir Path dir) throws IOException {
            api.respondWithBrokenOffBody(200, LARGE_ANSWER);
            val file = Files.writeString(dir.resolve("answer.json"), "earlier answer");

            assertThat(run(command.get(), withOutput(arguments, file))).isEqualTo(ERROR);
            assertThat(file).hasContent("earlier answer");
            assertThat(dir).isDirectoryNotContaining(path -> !path.equals(file));
        }

        @Test
        @DisplayName("a large answer to a change is not needed and does not fail the change")
        void whenChangeAnswerIsLargeThenChangeSucceeds() {
            api.respondWith(200, LARGE_ANSWER);

            assertThat(run(new WriteAttributeCommand(), "--name", "user.role", "--value", "1")).isZero();
        }

        private static String[] withOutput(List<String> arguments, Path file) {
            val all = new ArrayList<>(arguments);
            all.addAll(List.of("--output", file.toString()));
            return all.toArray(String[]::new);
        }
    }

    @MethodSource("invalidOptions")
    @ParameterizedTest(name = "{0}")
    @DisplayName("an option that takes JSON and gets something else is a usage error and nothing is sent")
    void whenJsonOptionInvalidThenUsageErrorAndNothingSent(String description, Supplier<Callable<Integer>> command,
            List<String> arguments) {
        assertThat(run(command.get(), arguments.toArray(String[]::new))).isEqualTo(USAGE_ERROR);
        assertThat(api.requests()).isEmpty();
    }

    static Stream<Arguments> invalidOptions() {
        return Stream.of(
                arguments("an entity that is text without quotes",
                        (Supplier<Callable<Integer>>) ReadAttributeCommand::new,
                        List.of("--entity", "alice", "--name", "user.role")),
                arguments("arguments that are no array", (Supplier<Callable<Integer>>) ReadAttributeCommand::new,
                        List.of("--name", "user.role", "--arguments", "42")),
                arguments("a value that is text without quotes",
                        (Supplier<Callable<Integer>>) WriteAttributeCommand::new,
                        List.of("--name", "user.role", "--value", "admin")),
                arguments("a write without value", (Supplier<Callable<Integer>>) WriteAttributeCommand::new,
                        List.of("--name", "user.role")),
                arguments("an entity of a delete that is no JSON",
                        (Supplier<Callable<Integer>>) DeleteAttributeCommand::new,
                        List.of("--entity", "{", "--name", "user.role")),
                arguments("a filter that is no object", (Supplier<Callable<Integer>>) ListAttributeCommand::new,
                        List.of("--filter", "[]")),
                arguments("a filter of a count that is no JSON",
                        (Supplier<Callable<Integer>>) CountAttributeCommand::new, List.of("--filter", "name")));
    }

    @Test
    @DisplayName("a node that cannot be reached is an error that names the node")
    void whenNodeUnreachableThenErrorNamesNode() {
        val url = api.url();
        api.close();

        assertThat(run(new CountAttributeCommand())).isEqualTo(ERROR);
        assertThat(err.toString()).contains(ERROR_UNREACHABLE.formatted(url));
    }

    @MethodSource("everyCommand")
    @ParameterizedTest(name = "{0}")
    @DisplayName("a URL without TLS is refused without --insecure, nothing is sent, and the error says what to do")
    void whenUrlWithoutTlsAndNotInsecureThenRefusedAndNothingSent(String description,
            Supplier<Callable<Integer>> command, List<String> arguments) {
        assertThat(runAt(api.url(), command.get(), arguments.toArray(String[]::new))).isEqualTo(ERROR);
        assertThat(api.requests()).isEmpty();
        assertThat(err.toString().strip()).isEqualTo(ERROR_LINE.formatted(ERROR_HTTP_WITHOUT_TLS));
    }

    static Stream<Arguments> everyCommand() {
        return Stream.of(
                arguments("read", (Supplier<Callable<Integer>>) ReadAttributeCommand::new,
                        List.of("--name", "user.role")),
                arguments("write", (Supplier<Callable<Integer>>) WriteAttributeCommand::new,
                        List.of("--name", "user.role", "--value", "1")),
                arguments("delete", (Supplier<Callable<Integer>>) DeleteAttributeCommand::new,
                        List.of("--name", "user.role")),
                arguments("list", (Supplier<Callable<Integer>>) ListAttributeCommand::new, List.of()),
                arguments("count", (Supplier<Callable<Integer>>) CountAttributeCommand::new, List.of()));
    }

    @Test
    @DisplayName("a URL with TLS needs no --insecure, so the request goes out to the node")
    void whenUrlWithTlsAndNotInsecureThenRequestGoesOut() {
        val url = api.url().replace("http://", "https://");
        api.close();

        assertThat(runAt(url, new CountAttributeCommand())).isEqualTo(ERROR);
        assertThat(err.toString()).contains(ERROR_UNREACHABLE.formatted(url));
    }

    @Nested
    @DisplayName("a node whose TLS certificate the client does not trust")
    class UntrustedCertificate {

        private AttributeApiStub tlsApi;

        @BeforeEach
        void setUp(@TempDir Path directory) throws IOException, GeneralSecurityException {
            tlsApi = AttributeApiStub.withTls(TestTlsMaterial.generate(directory));
            tlsApi.respondWith(200, "7");
        }

        @AfterEach
        void tearDown() {
            tlsApi.close();
        }

        @Test
        @DisplayName("is not talked to without --insecure, so nothing is sent")
        void whenNotInsecureThenUnreachableAndNothingSent() {
            assertThat(runAt(tlsApi.url(), new CountAttributeCommand())).isEqualTo(ERROR);
            assertThat(tlsApi.requests()).isEmpty();
            assertThat(err.toString()).contains(ERROR_UNREACHABLE.formatted(tlsApi.url()));
        }

        @Test
        @DisplayName("is talked to with --insecure, so the request goes out and is answered")
        void whenInsecureThenRequestGoesOut() {
            assertThat(runAt(tlsApi.url(), new CountAttributeCommand(), "--insecure")).isZero();
            assertThat(tlsApi.requests()).hasSize(1);
            assertThat(out.toString().strip()).endsWith("7");
        }
    }

    @Test
    @DisplayName("a request the API rejects exits with 1 and prints the detail of its problem detail")
    void whenApiRejectsThenExitOneWithDetail() {
        api.respondWithProblem(400, """
                {"title": "Bad Request", "status": 400, "detail": "%s"}""".formatted(REJECTION));

        assertThat(run(new WriteAttributeCommand(), "--name", "user.role", "--value", "1")).isOne();
        assertThat(err.toString().strip()).isEqualTo(ERROR_LINE.formatted(ERROR_REJECTED.formatted(400, REJECTION)));
    }

    @MethodSource
    @ParameterizedTest(name = "{0}")
    @DisplayName("a rejection without a detail prints the reason phrase of its status")
    void whenRejectionHasNoDetailThenReasonPhraseOfStatus(String description, int status, String body,
            boolean problem) {
        respond(status, body, problem);

        assertThat(run(new CountAttributeCommand())).isOne();
        assertThat(err.toString().strip()).isEqualTo(
                ERROR_LINE.formatted(ERROR_REJECTED.formatted(status, HttpStatus.valueOf(status).getReasonPhrase())));
    }

    static Stream<Arguments> whenRejectionHasNoDetailThenReasonPhraseOfStatus() {
        return Stream.of(arguments("a problem detail without detail", 405, """
                {"title": "Method Not Allowed", "status": 405}""", true),
                arguments("an answer without a body", 401, "", false),
                arguments("a page of a proxy", 502, "<html><body>Bad Gateway</body></html>", false),
                arguments("a problem detail that is no JSON", 500, "{ this is no JSON", true));
    }

    static Stream<Arguments> notFoundWithoutTypeOfNoValue() {
        return Stream.of(arguments("a problem detail of a node without the Attribute API", """
                {"title": "Not Found", "status": 404, "detail": "The node offers nothing at this path."}""", true),
                arguments("the error body of an older node", """
                        {"status": 404, "error": "Not Found", "path": "/api/attributes/volatile/read"}""", false));
    }

    private void respond(int status, String body, boolean problem) {
        if (problem) {
            api.respondWithProblem(status, body);
        } else {
            api.respondWith(status, body);
        }
    }

    // The stub answers without TLS, which a command accepts only with --insecure.
    private int run(Callable<Integer> command, String... arguments) {
        val args = new ArrayList<>(List.of("--insecure"));
        args.addAll(List.of(arguments));
        return runAt(api.url(), command, args.toArray(String[]::new));
    }

    private int runAt(String url, Callable<Integer> command, String... arguments) {
        val cli  = new CommandLine(command);
        val args = new ArrayList<>(List.of("--url", url, "--attribute-repository", "volatile"));
        args.addAll(List.of(arguments));
        cli.setOut(new PrintWriter(out, true));
        cli.setErr(new PrintWriter(err, true));
        return cli.execute(args.toArray(String[]::new));
    }

    private static Value bodyOf(AttributeApiStub.ApiRequest request) {
        return json(request.body());
    }

    private static Value json(String text) {
        return ValueJsonMarshaller.json(text);
    }
}
