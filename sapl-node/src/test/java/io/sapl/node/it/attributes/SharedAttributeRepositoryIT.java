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
package io.sapl.node.it.attributes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.node.cli.SaplNodeCli;
import io.sapl.node.it.BaseIntegrationTest;
import io.sapl.pdp.remote.RemotePolicyDecisionPoint;
import lombok.val;
import picocli.CommandLine;
import reactor.core.Disposable;

/**
 * Several nodes whose PDP id uses the same attribute repository instance on a
 * database. Clients write through the Attribute API of a node, and every node
 * decides with a policy whose obligation shows the attribute values at two
 * addresses. Every transaction puts the same text at both addresses, so a
 * decision with two different texts would show half a transaction.
 */
@Timeout(value = 10, unit = TimeUnit.MINUTES)
@DisplayName("Nodes that share an attribute repository instance on a database")
class SharedAttributeRepositoryIT extends BaseIntegrationTest {

    private static final String   POLICIES_PATH     = "it/policies/shared-attribute-repository/";
    private static final String   DATABASE_HOST     = "database";
    private static final String   DATABASE_PASSWORD = "Uk4-shared-attribute-repository";
    private static final String   INSTANCE_SETTING  = "IO_SAPL_PDP_EMBEDDED_ATTRIBUTEREPOSITORIES_INSTANCES_SHARED_";
    private static final String   WRITE_PATH        = "/api/attributes/shared/write";
    private static final String   READ_PATH         = "/api/attributes/shared/read";
    private static final Duration WAIT              = Duration.ofSeconds(30);

    /** The options of the attributes commands that name the address the commands work on. */
    private static final String[] ALICE_ROLE = { "--entity", "\"alice\"", "--name", "user.role" };

    private static final AuthorizationSubscription SUBSCRIPTION = AuthorizationSubscription.of("Willi", "eat", "apple");

    /** What the obligation of a decision shows, null where an address has no text. */
    private record Shown(@Nullable String a, @Nullable String b) {

        static final Shown NOTHING = new Shown(null, null);

        static Shown of(String text) {
            return new Shown(text, text);
        }

        static Shown of(AuthorizationDecision decision) {
            if (decision.obligations().size() == 1 && decision.obligations().getFirst() instanceof ObjectValue shown) {
                return new Shown(textOf(shown, "a"), textOf(shown, "b"));
            }
            return NOTHING;
        }

        private static @Nullable String textOf(ObjectValue shown, String key) {
            return shown.get(key) instanceof TextValue(var text) ? text : null;
        }
    }

    /** What a command of the node answered. */
    private record Answer(int exitCode, String out, String err) {}

    enum Database {

        POSTGRES(
                "postgres:18.6",
                5432,
                ".*database system is ready to accept connections.*\\n",
                2,
                Map.of("TYPE", "postgres", "DATABASE", "postgres", "USERNAME", "postgres", "PASSWORD",
                        DATABASE_PASSWORD)),
        MONGO("mongo:8.0", 27017, ".*Waiting for connections.*\\n", 1, Map.of("TYPE", "mongo", "DATABASE", "sapl")),
        REDIS("redis:8", 6379, ".*Ready to accept connections.*\\n", 1, Map.of("TYPE", "redis"));

        private final String              image;
        private final int                 port;
        private final String              readyLog;
        private final int                 readyLogTimes;
        private final Map<String, String> settings;

        Database(String image, int port, String readyLog, int readyLogTimes, Map<String, String> settings) {
            this.image         = image;
            this.port          = port;
            this.readyLog      = readyLog;
            this.readyLogTimes = readyLogTimes;
            this.settings      = settings;
        }

        GenericContainer<?> startOn(Network network) throws IOException, InterruptedException {
            val container = new GenericContainer<>(DockerImageName.parse(image)).withNetwork(network)
                    .withNetworkAliases(DATABASE_HOST).withEnv("POSTGRES_PASSWORD", DATABASE_PASSWORD)
                    .waitingFor(Wait.forLogMessage(readyLog, readyLogTimes));
            if (this == MONGO) {
                container.withCommand("--replSet", "rs0", "--bind_ip_all");
            }
            container.start();
            if (this == MONGO) {
                // The repository on MongoDB needs a replica set, and its one member is known
                // to the nodes by the name of the database in the network.
                val initiated = container.execInContainer("mongosh", "--quiet", "--eval",
                        "rs.initiate({_id: 'rs0', members: [{_id: 0, host: '%s:%d'}]})".formatted(DATABASE_HOST, port));
                assertThat(initiated.getExitCode()).isZero();
            }
            return container;
        }

        void configure(GenericContainer<?> node) {
            node.withEnv(INSTANCE_SETTING + "HOST", DATABASE_HOST)
                    .withEnv(INSTANCE_SETTING + "PORT", String.valueOf(port))
                    .withEnv(INSTANCE_SETTING + "ALLOWINSECURETRANSPORT", "true");
            settings.forEach((setting, value) -> node.withEnv(INSTANCE_SETTING + setting, value));
        }
    }

    /**
     * A database and three nodes on it. The first and the last node offer the
     * Attribute API, the one in the middle does not. Every node is watched by a
     * client that keeps what its decisions show.
     */
    private final class Nodes implements AutoCloseable {

        /** Which of the nodes offer the Attribute API, in their order. */
        private static final List<Boolean> ATTRIBUTE_API_OF_NODES = List.of(true, false, true);

        private final Network                   network  = Network.newNetwork();
        private final HttpClient                http     = HttpClient.newHttpClient();
        private final List<GenericContainer<?>> started  = new ArrayList<>(ATTRIBUTE_API_OF_NODES.size() + 1);
        private final List<Disposable>          watching = new ArrayList<>(ATTRIBUTE_API_OF_NODES.size() + 1);
        private final List<List<Shown>>         shown    = new ArrayList<>(ATTRIBUTE_API_OF_NODES.size() + 1);

        Nodes(Database database) throws IOException, InterruptedException {
            started.add(database.startOn(network));
            for (val attributeApi : ATTRIBUTE_API_OF_NODES) {
                val node = createSaplNodeContainerWithoutTls(POLICIES_PATH).withNetwork(network)
                        .withEnv("IO_SAPL_NODE_ALLOWNOAUTH", "true")
                        .withEnv("IO_SAPL_NODE_ATTRIBUTEAPI_ENABLED", String.valueOf(attributeApi));
                database.configure(node);
                node.start();
                started.add(node);
                val pdp       = RemotePolicyDecisionPoint.builder().http().baseUrl(getHttpBaseUrl(node))
                        .allowInsecureTransport().build();
                val decisions = new CopyOnWriteArrayList<Shown>();
                shown.add(decisions);
                watching.add(pdp.decide(SUBSCRIPTION).map(Shown::of).subscribe(decisions::add));
            }
            await().atMost(WAIT).until(() -> shown.stream().noneMatch(List::isEmpty));
        }

        /** Runs sapl attributes with the given command and options at a node. */
        Answer sapl(int node, String attributeRepository, String command, String... options) {
            val arguments = new ArrayList<>(List.of("attributes", command, "--url", urlOf(node), "--insecure",
                    "--attribute-repository", attributeRepository));
            arguments.addAll(List.of(options));
            val out = new StringWriter();
            val err = new StringWriter();
            val cli = new CommandLine(new SaplNodeCli());
            cli.setOut(new PrintWriter(out, true));
            cli.setErr(new PrintWriter(err, true));
            val exitCode = cli.execute(arguments.toArray(String[]::new));
            return new Answer(exitCode, out.toString().strip(), err.toString().strip());
        }

        private String urlOf(int node) {
            return getHttpBaseUrl(started.get(node + 1));
        }

        List<List<Shown>> shown() {
            return shown;
        }

        int write(int node, String text) {
            return post(node, WRITE_PATH, """
                    {"operations": [{"name": "demo.a", "value": "%s"}, {"name": "demo.b", "value": "%s"}]}"""
                    .formatted(text, text)).statusCode();
        }

        HttpResponse<String> read(int node) {
            return post(node, READ_PATH, """
                    {"name": "demo.a"}
                    """);
        }

        private HttpResponse<String> post(int node, String path, String body) {
            val request = HttpRequest.newBuilder(URI.create(urlOf(node) + path))
                    .header("Content-Type", "application/json").POST(BodyPublishers.ofString(body)).build();
            return http.sendAsync(request, BodyHandlers.ofString()).orTimeout(WAIT.toSeconds(), TimeUnit.SECONDS)
                    .join();
        }

        @Override
        public void close() {
            watching.forEach(Disposable::dispose);
            http.close();
            started.reversed().forEach(GenericContainer::stop);
            network.close();
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Database.class)
    @DisplayName("Every value one node writes changes the decisions of all nodes once and in order, also of a node without Attribute API")
    void whenOneNodeWritesThenEveryNodeDecidesOnEveryValueInOrder(Database database)
            throws IOException, InterruptedException {
        val texts = IntStream.rangeClosed(1, 20).mapToObj("v-%04d"::formatted).toList();

        try (val nodes = new Nodes(database)) {
            assertThat(nodes.read(1).statusCode()).isEqualTo(404);

            for (val text : texts) {
                assertThat(nodes.write(0, text)).isEqualTo(204);
                await().atMost(WAIT)
                        .until(() -> nodes.shown().stream().allMatch(shown -> Shown.of(text).equals(shown.getLast())));
            }

            val expected = new ArrayList<Shown>(List.of(Shown.NOTHING));
            texts.stream().map(Shown::of).forEach(expected::add);
            assertThat(nodes.shown()).allSatisfy(shown -> assertThat(shown).containsExactlyElementsOf(expected));
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Database.class)
    @DisplayName("When two nodes write at once, all nodes end on the same value, see the values in one order and never half a transaction")
    void whenTwoNodesWriteAtOnceThenAllNodesAgree(Database database) throws IOException, InterruptedException {
        val perWriter = 100;
        val writers   = List.of(0, 2);

        try (val nodes = new Nodes(database)) {
            val writing = writers.stream()
                    .map(writer -> CompletableFuture.supplyAsync(() -> IntStream.rangeClosed(1, perWriter)
                            .map(number -> nodes.write(writer, "w%d-%04d".formatted(writer, number))).boxed().toList()))
                    .toList();
            assertThat(writing).allSatisfy(statuses -> assertThat(statuses.orTimeout(2, TimeUnit.MINUTES).join())
                    .hasSize(perWriter).containsOnly(204));

            val last = nodes.read(0);
            assertThat(last.statusCode()).isEqualTo(200);
            assertThat(nodes.read(2).body()).isEqualTo(last.body());
            await().atMost(WAIT).until(() -> nodes.shown().stream()
                    .allMatch(shown -> "\"%s\"".formatted(shown.getLast().a()).equals(last.body())));

            assertThat(nodes.shown()).allSatisfy(
                    shown -> assertThat(shown).allSatisfy(decision -> assertThat(decision.a()).isEqualTo(decision.b()))
                            .satisfies(decisions -> assertThat(writers)
                                    .allSatisfy(writer -> assertThat(textsOf(decisions, "w%d-".formatted(writer)))
                                            .isSorted().doesNotHaveDuplicates())));
            assertThat(nodes.shown()).allSatisfy(one -> assertThat(nodes.shown()).allSatisfy(
                    other -> assertThat(commonOf(one, other)).containsExactlyElementsOf(commonOf(other, one))));
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Database.class)
    @DisplayName("The attributes commands of the node write, read, list, count and delete through the Attribute API, and what one node wrote another reads")
    void whenAttributesCommandsRunAgainstNodesThenTheyWorkOnTheSharedValues(Database database)
            throws IOException, InterruptedException {
        val value = "\"admin\"";

        try (val nodes = new Nodes(database)) {
            assertThat(
                    nodes.sapl(0, "shared", "write", "--entity", "\"alice\"", "--name", "user.role", "--value", value)
                            .exitCode())
                    .isZero();
            assertThat(nodes.sapl(2, "shared", "read", ALICE_ROLE)).returns(0, Answer::exitCode).returns(value,
                    Answer::out);
            assertThat(nodes.sapl(2, "shared", "count")).returns(0, Answer::exitCode).returns("1", Answer::out);
            assertThat(nodes.sapl(2, "shared", "list", "--filter", "{\"library\":\"user\"}"))
                    .returns(0, Answer::exitCode).extracting(listed -> ValueJsonMarshaller.json(listed.out()))
                    .isInstanceOfSatisfying(ArrayValue.class, listed -> assertThat(listed).hasSize(1));

            assertThat(nodes.sapl(2, "shared", "delete", ALICE_ROLE).exitCode()).isZero();
            assertThat(nodes.sapl(0, "shared", "read", ALICE_ROLE).exitCode()).isEqualTo(1);
            assertThat(nodes.sapl(0, "shared", "count")).returns(0, Answer::exitCode).returns("0", Answer::out);
        }
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Database.class)
    @DisplayName("A command that names an instance the node does not have fails and names the instance, and a node without Attribute API fails every command")
    void whenInstanceUnknownOrNoAttributeApiThenCommandFails(Database database)
            throws IOException, InterruptedException {
        val unknown = "nosuchinstance";

        try (val nodes = new Nodes(database)) {
            assertThat(nodes.sapl(0, unknown, "count")).returns(1, Answer::exitCode).extracting(Answer::err).asString()
                    .contains(unknown);
            assertThat(nodes.sapl(0, unknown, "write", "--name", "demo.a", "--value", "1").exitCode()).isEqualTo(1);
            assertThat(nodes.sapl(1, "shared", "count")).returns(1, Answer::exitCode).extracting(Answer::err).asString()
                    .doesNotContain("shared");
            assertThat(nodes.sapl(0, "shared", "count")).returns(0, Answer::exitCode).returns("0", Answer::out);
        }
    }

    private static List<String> textsOf(List<? extends Shown> decisions, String prefix) {
        return decisions.stream().map(Shown::a).filter(text -> text != null && text.startsWith(prefix)).toList();
    }

    /** The decisions of one node that another node made as well, in the order of the one. */
    private static List<Shown> commonOf(List<? extends Shown> one, List<? extends Shown> other) {
        return one.stream().filter(other::contains).map(Shown.class::cast).toList();
    }
}
