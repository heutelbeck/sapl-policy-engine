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
package io.sapl.node.http.attributes;

import static io.sapl.attributes.repository.AttributeRepositoryRegistry.VOLATILE;
import static io.sapl.node.http.ProblemDetailAssertions.problemDetailOf;
import static java.util.Objects.requireNonNull;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.Registered;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.Transaction;
import lombok.val;

/**
 * The Attribute API over HTTP on the attribute repository of a node without
 * authentication.
 * The repositories on databases are checked by their own contract tests.
 */
@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("The Attribute API of a node without authentication")
class AttributeApiTests {

    @TempDir
    static Path pdpDirectory;

    @DynamicPropertySource
    static void node(DynamicPropertyRegistry registry) {
        registry.add("io.sapl.pdp.embedded.config-path", pdpDirectory::toString);
        registry.add("io.sapl.pdp.embedded.policies-path", pdpDirectory::toString);
        registry.add("io.sapl.node.allow-no-auth", () -> "true");
        registry.add("io.sapl.node.rsocket.port", () -> "0");
        registry.add("server.ssl.enabled", () -> "false");
    }

    private static final String DEFAULT_PDP_ID = "default";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AttributeRepositoryRegistry registry;

    /** Removes every value the tests before wrote. */
    @BeforeEach
    void setUp() {
        val repository = ((Registered) registry.repositoryFor(DEFAULT_PDP_ID, VOLATILE)).repository();
        val reader     = (AttributeRepositoryReader) repository;
        val removes    = reader.list(DEFAULT_PDP_ID, AttributeFilter.ALL, 0, Integer.MAX_VALUE).keySet().stream()
                .map(address -> (AttributeOperation) new Remove(address)).toArray(AttributeOperation[]::new);
        val done       = new CompletableFuture<Object>();
        repository.publish(Transaction.of(DEFAULT_PDP_ID, removes), done::complete);
        assertThat(done).succeedsWithin(Duration.ofSeconds(20));
    }

    @Test
    @DisplayName("a value written is read back bare, with every digit of its numbers and of the address")
    void whenWrittenThenReadBackExactly() throws Exception {
        send("write", """
                {"operations": [{"entity": {"id": 0.10000000000000000000001}, "name": "sapl.role",
                                 "arguments": [42, "text"], "value": 1.00000000000000000000001}]}""")
                .andExpect(status().isNoContent());

        send("read", """
                {"entity": {"id": 0.10000000000000000000001}, "name": "sapl.role", "arguments": [42.0, "text"]}""")
                .andExpect(status().isOk()).andExpect(content().string("1.00000000000000000000001"));
    }

    @Test
    @DisplayName("a second write replaces the value")
    void whenWrittenTwiceThenSecondValueRead() throws Exception {
        send("write", "{\"operations\": [{\"name\": \"sapl.upsert\", \"value\": \"first\"}]}");
        send("write", "{\"operations\": [{\"name\": \"sapl.upsert\", \"value\": \"second\"}]}")
                .andExpect(status().isNoContent());

        send("read", "{\"name\": \"sapl.upsert\"}").andExpect(content().string("\"second\""));
    }

    @Test
    @DisplayName("a value whose time to live passed is not found")
    void whenTtlPassedThenNotFound() throws Exception {
        send("write", "{\"operations\": [{\"name\": \"sapl.ending\", \"value\": 1, \"ttl\": 1}]}")
                .andExpect(status().isNoContent());

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> send("read", "{\"name\": \"sapl.ending\"}").andExpect(status().isNotFound()));
    }

    @Test
    @DisplayName("a deleted value is not found, and deleting where there is no value answers 204")
    void whenDeletedThenNotFound() throws Exception {
        send("write", "{\"operations\": [{\"name\": \"sapl.deleted\", \"value\": 1}]}");

        send("delete", "{\"addresses\": [{\"name\": \"sapl.deleted\"}, {\"name\": \"sapl.never\"}]}")
                .andExpect(status().isNoContent());
        send("read", "{\"name\": \"sapl.deleted\"}").andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a write with an invalid operation answers 400 and applies none of its operations")
    void whenWriteHasInvalidOperationThenNoneApplied() throws Exception {
        send("write", """
                {"operations": [{"name": "sapl.first", "value": 1}, {"name": "unqualified", "value": 2}]}""")
                .andExpect(status().isBadRequest());

        send("read", "{\"name\": \"sapl.first\"}").andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("a body that is no JSON answers a problem detail of 400 that says why")
    void whenBodyNoJsonThenBadRequest() throws Exception {
        val response = send("write", "[ { this is no JSON").andReturn().getResponse();

        assertThat(problemDetailOf(response, HttpStatus.BAD_REQUEST).path("detail").asString()).isNotBlank();
    }

    @Test
    @DisplayName("the path forms of earlier versions are gone")
    void whenOldPathFormThenNotServed() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.role").contentType(MediaType.APPLICATION_JSON).content("""
                {"value": 1}""")).andExpect(status().is4xxClientError());
    }

    @Test
    @DisplayName("lists every value once, page by page, the same on every request, and counts them")
    void whenPagedThenEveryValueOnce() throws Exception {
        val names = IntStream.range(0, 100).mapToObj(i -> "limit.offset" + i).toList();
        send("write",
                names.stream().map(name -> "{\"entity\": \"sapl\", \"name\": \"" + name + "\", \"value\": 1}")
                        .collect(Collectors.joining(",", "{\"operations\": [", "]}")))
                .andExpect(status().isNoContent());

        val collected = new ArrayList<String>();
        for (var offset = 0; offset < 100; offset += 20) {
            val page  = "{\"limit\": 20, \"offset\": " + offset + "}";
            val first = namesOf(send("list", page));
            assertThat(first).hasSize(20).isEqualTo(namesOf(send("list", page)));
            collected.addAll(first);
        }

        assertThat(collected).containsExactlyInAnyOrderElementsOf(names);
        mockMvc.perform(post("/api/attributes/volatile/count")).andExpect(content().string("100"));
    }

    @Test
    @DisplayName("lists and counts the values a filter selects")
    void whenFilteredThenSelected() throws Exception {
        send("write",
                """
                        {"operations": [{"name": "time.now", "value": 1}, {"name": "time.zone", "value": 2},
                                        {"entity": "alice", "name": "time.zone", "value": 3}, {"name": "user.role", "value": 4}]}""");

        val filter = "{\"filter\": {\"library\": \"time\", \"environment\": true}}";
        assertThat(namesOf(send("list", filter))).containsExactlyInAnyOrder("time.now", "time.zone");
        send("count", filter).andExpect(content().string("2"));
    }

    private ResultActions send(String operation, String body) throws Exception {
        return mockMvc.perform(
                post("/api/attributes/volatile/" + operation).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static List<String> namesOf(ResultActions result) throws Exception {
        val listed = (ArrayValue) ValueJsonMarshaller.json(result.andReturn().getResponse().getContentAsString());
        return listed.stream().map(entry -> ((TextValue) requireNonNull(((ObjectValue) entry).get("name"))).value())
                .toList();
    }
}
