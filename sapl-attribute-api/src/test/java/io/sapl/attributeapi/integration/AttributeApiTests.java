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
package io.sapl.attributeapi.integration;

import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.attributeapi.AttributeApiTestApplication;
import io.sapl.attributes.repository.AttributeFilter;
import io.sapl.attributes.repository.AttributeOperation;
import io.sapl.attributes.repository.AttributeOperation.Remove;
import io.sapl.attributes.repository.AttributeRepository;
import io.sapl.attributes.repository.AttributeRepositoryReader;
import io.sapl.attributes.repository.Transaction;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import lombok.val;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Attribute API over HTTP on the attribute repository of the application.
 * The repositories on databases are checked by their own contract tests.
 */
@SpringBootTest(classes = AttributeApiTestApplication.class, properties = { "io.sapl.attribute-api.enabled=true",
        "io.sapl.attribute-api.allow-no-auth=true", "io.sapl.attribute-api.allow-basic-auth=false",
        "io.sapl.attribute-api.allow-api-key-auth=false", "io.sapl.attribute-api.allow-oauth2-auth=false" })
@AutoConfigureMockMvc
class AttributeApiTests {

    private static final String DEFAULT_PDP_ID = "default";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private AttributeRepository repository;

    /** Removes every value the tests before put. */
    @BeforeEach
    void setUp() {
        val reader  = (AttributeRepositoryReader) repository;
        val removes = reader.list(DEFAULT_PDP_ID, AttributeFilter.ALL, 0, Integer.MAX_VALUE).keySet().stream()
                .map(address -> (AttributeOperation) new Remove(address)).toArray(AttributeOperation[]::new);
        val done    = new CompletableFuture<Object>();
        repository.publish(Transaction.of(removes), done::complete);
        assertThat(done).succeedsWithin(Duration.ofSeconds(20));
    }

    @Test
    @DisplayName("PUT /api/attributes/{name} returns 204")
    void whenGlobalAttributePublishedThenHttpCreated() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.role").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_1",
                  "ttl": 60
                 }
                """)).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("PUT /api/attributes/sapl.test/{name} returns 204")
    void whenAttributeWithEntityIsPublishedThenHttpCreated() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.test/sapl.role").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_2",
                  "ttl": 60
                  }
                """)).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("PUT global attribute to /api/attributes/{name} without a ttl field returns 204 and never expires")
    void whenGlobalAttributeWithoutTtlIsPublishedThenHttpCreated() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.no_ttl").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "no_ttl" }
                	""")).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.no_ttl")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"no_ttl\"");
    }

    @Test
    @DisplayName("DELETE global attribute /api/attributes/{name} returns 204 and removes the global attribute")
    void whenGlobalAttributeIsDeletedThenHttpNoContent() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.global_attribute").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "justAValue", "ttl": 60 }
                """)).andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/attributes/sapl.global_attribute")).andExpect(status().isNoContent());

        mockMvc.perform(get("/api/attributes/sapl.global_attribute")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("GET count of /api/attributes?count=true returns total of stored attributes for current tenant")
    void whenHundredDifferentAttributesArePublishedThenCountReturnsHundred() throws Exception {
        MvcResult before      = mockMvc.perform(get("/api/attributes?count=true")).andExpect(status().isOk())
                .andReturn();
        long      countBefore = Long.parseLong(before.getResponse().getContentAsString());

        for (int i = 0; i < 100; i++) {
            mockMvc.perform(put("/api/attributes/sapl.test/test.attribute" + i).contentType(MediaType.APPLICATION_JSON)
                    .content("{ \"value\": \"limitOffset_%d\", \"ttl\": 60 }".formatted(i)))
                    .andExpect(status().isNoContent());
        }
        MvcResult after      = mockMvc.perform(get("/api/attributes?count=true")).andExpect(status().isOk())
                .andReturn();
        long      countAfter = Long.parseLong(after.getResponse().getContentAsString());

        assertThat(countAfter - countBefore).isEqualTo(100);
    }

    @Test
    @DisplayName("GET /api/attributes?limit=20&offset=X lists every attribute once, page by page, the same on every request")
    void whenARequestIsUsingLimitAndOffsetThenTheReturnedAttributesAreNotDuplicated() throws Exception {
        List<String> pushedNames = new ArrayList<>(100);

        for (int i = 0; i < 100; i++) {
            String name = "limit.offset" + i;
            pushedNames.add(name);
            mockMvc.perform(put("/api/attributes/sapl.test/" + name).contentType(MediaType.APPLICATION_JSON)
                    .content("{ \"value\": \"test_%d\", \"ttl\": 60 }".formatted(i))).andExpect(status().isNoContent());
        }

        List<String> collectedNames = new ArrayList<>();

        for (int offset = 0; offset < 100; offset += 20) {
            MvcResult firstRequest  = mockMvc.perform(get("/api/attributes?limit=20&offset=" + offset))
                    .andExpect(status().isOk()).andReturn();
            MvcResult secondRequest = mockMvc.perform(get("/api/attributes?limit=20&offset=" + offset))
                    .andExpect(status().isOk()).andReturn();

            assertThat(namesOf(firstRequest)).hasSize(20).isEqualTo(namesOf(secondRequest));
            collectedNames.addAll(namesOf(firstRequest));
        }

        assertThat(collectedNames).containsExactlyInAnyOrderElementsOf(pushedNames);
    }

    @Test
    @DisplayName("PUT /api/attributes/sapl.test/{name} returns error for unqualified name")
    void whenPublishAnAttributeWithInvalidNameThenReturnHttpBadRequest() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.test/sapl").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_3",
                  "ttl": 60
                 }
                """)).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("GET /api/attributes/sapl.test/{name} returns test_4 value")
    void whenGetSentForAGlobalAttributeThenReturnTheExpectedValue() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.deletion").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_4",
                  "ttl": 60
                  }
                """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.deletion")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test_4\"");
    }

    @Test
    @DisplayName("DELETE /api/attributes/sapl.test/{name} returns 204")
    void whenPublishAndDeleteAndAttributeThenHttpCreatedAndHttpNoContent() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.test/sapl.publishAndDelete").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        { "value": "test_5",
                          "ttl": 60
                          }
                        """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.test/sapl.publishAndDelete"))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test_5\"");

        mockMvc.perform(delete("/api/attributes/sapl.test/sapl.publishAndDelete")).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("TTL expires for /api/attributes/sapl.test/{name} and shows no content")
    void whenTtlExpiredThenHttpNotFound() throws Exception {
        mockMvc.perform(
                put("/api/attributes/sapl.test/sapl.ttlExpired").contentType(MediaType.APPLICATION_JSON).content("""
                        { "value": "test_6",
                          "ttl": 1
                          }
                        """)).andExpect(status().isNoContent());

        Awaitility.await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> mockMvc
                .perform(get("/api/attributes/sapl.test/sapl.ttlExpired")).andExpect(status().isNotFound()));
    }

    @Test
    @DisplayName("PUT /api/attributes/{name} twice answers 204 both times and the second value is read")
    void whenAttributePublishedTwiceThenBothNoContentAndSecondValueRead() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.upsert").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_7",
                  "ttl": 60
                 }
                """)).andExpect(status().isNoContent());

        mockMvc.perform(put("/api/attributes/sapl.upsert").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_7_updated",
                  "ttl": 60
                 }
                """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.upsert")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test_7_updated\"");
    }

    @Test
    @DisplayName("GET /api/attributes?count=true returns the number of published attributes")
    void whenAttributesAreCountedThenReturnTheExpectedValue() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.count").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "test_8",
                  "ttl": 60
                 }
                """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes?count=true")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("1");
    }

    @Test
    @DisplayName("GET /api/attributes/{name}?arg=X converts the number argument properly and returns the right value")
    void whenGetAttributeWithNumberArgumentThenHttpAnswerIsInExpectedFormat() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.arguments?arg=42").contentType(MediaType.APPLICATION_JSON).content("""
                { "value": "aValue", "ttl": 60 }
                """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.arguments?arg=42")).andExpect(status().isOk())
                .andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"aValue\"");
    }

    @Test
    @DisplayName("GET /api/attributes/{name}?arg=X converts the text argument properly and returns the right value")
    void whenGetAttributeWithTextArgumentThenHttpAnswerIsInExpectedFormat() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.arguments?arg=this-is-text").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        { "value": "bValue", "ttl": 60 }
                        """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.arguments?arg=this-is-text"))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"bValue\"");
    }

    @Test
    @DisplayName("GET /api/attributes/{name}?arg=X&arg= converts multiple arguments properly and returns the right value")
    void whenGetAttributeWithMultipleArgumentsThenReturnArgumentsInExpectedFormat() throws Exception {
        mockMvc.perform(put("/api/attributes/sapl.multi_arguments?arg=42&arg=this-is-text")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        { "value": "cValue", "ttl": 60 }
                        """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.multi_arguments?arg=42&arg=this-is-text"))
                .andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"cValue\"");
    }

    @Test
    @DisplayName("DELETE of an attribute that does not exist returns 204, since there is nothing left to remove")
    void whenAttributeIsNonExistentAndDeleteIsRequestedThenReturnHttpNoContent() throws Exception {
        mockMvc.perform(delete("/api/attributes/sapl.test/sapl.deleteNonExisting")).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("PATCH with valid batch stores all attributes")
    void whenPatchWithValidBatchIsUsedThenStoreAttributes() throws Exception {
        mockMvc.perform(patch("/api/attributes").contentType(MediaType.APPLICATION_JSON).content("""
                 [ { "op": "put", "name": "sapl.batch1", "value": "test1" },
                         { "op": "put", "entity": "sapl.batch", "name": "sapl.batch2", "value": "test2", "ttl": 60 },
                         { "op": "put", "name": "sapl.batch3", "arguments": [42], "value": "test3", "ttl": 60 } ]
                """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.batch1")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test1\"");

        result = mockMvc.perform(get("/api/attributes/sapl.batch/sapl.batch2")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test2\"");

        result = mockMvc.perform(get("/api/attributes/sapl.batch3?arg=42")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test3\"");

        mockMvc.perform(patch("/api/attributes").contentType(MediaType.APPLICATION_JSON).content("""
                [ { "op": "put", "name": "sapl.batch1", "value": "updated" } ]
                """)).andExpect(status().isNoContent());

        result = mockMvc.perform(get("/api/attributes/sapl.batch1")).andExpect(status().isOk()).andReturn();

        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"updated\"");
    }

    @Test
    @DisplayName("PATCH with valid batch and at least one delete is stored and deleted properly")
    void whenPatchWithValidBatchAndDeleteThenIsStoredAndDeleted() throws Exception {
        mockMvc.perform(patch("/api/attributes").contentType(MediaType.APPLICATION_JSON).content("""
                 [ { "op": "put", "name": "sapl.batch1", "value": "test1" },
                         { "op": "put", "entity": "sapl.batch", "name": "sapl.batch2", "value": "test2", "ttl": 60 },
                         { "op": "delete", "entity": "sapl.batch", "name": "sapl.batch2" } ]
                """)).andExpect(status().isNoContent());

        MvcResult result = mockMvc.perform(get("/api/attributes/sapl.batch1")).andExpect(status().isOk()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("\"test1\"");

        mockMvc.perform(get("/api/attributes/sapl.batch/sapl.batch2")).andExpect(status().isNotFound()).andReturn();
    }

    @Test
    @DisplayName("PATCH with an invalid batch is rejected")
    void whenPatchWithInvalidBatchSentThenItsRejected() throws Exception {
        mockMvc.perform(patch("/api/attributes").contentType(MediaType.APPLICATION_JSON).content("""
                 [ { this is not a batch
                """)).andExpect(status().isInternalServerError());
    }

    @Test
    @DisplayName("PATCH with an valid batch format but invalid attribute is not executed")
    void whenPatchIsValidButAttributeInvalidThenDoNoExecute() throws Exception {
        mockMvc.perform(patch("/api/attributes").contentType(MediaType.APPLICATION_JSON).content("""
                 [ { "op": "put", "name": "sapl.batch1", "value": "test1" },
                         { "op": "put", "entity": "", "name": "invalid", "value": "test2", "ttl": 60 } ]
                """)).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/attributes/sapl.batch1")).andExpect(status().isNotFound());
    }

    private static List<String> namesOf(MvcResult result) throws Exception {
        var parsed = (ArrayValue) ValueJsonMarshaller.json(result.getResponse().getContentAsString());
        return parsed.stream().map(entry -> {
            Value name = ((ObjectValue) entry).get("name");
            return ((TextValue) Objects.requireNonNull(name, "attribute entry missing 'name' field")).value();
        }).toList();
    }

}
