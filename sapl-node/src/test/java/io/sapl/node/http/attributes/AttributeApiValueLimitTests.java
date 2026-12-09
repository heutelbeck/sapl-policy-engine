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

import static io.sapl.node.http.ProblemDetailAssertions.problemDetail;
import static org.awaitility.Awaitility.await;

import java.io.IOException;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;

import lombok.val;

/**
 * The Attribute API of a node whose PDP id names a largest value for its
 * attribute repository. The database of the repository cannot be reached,
 * since a value larger than the limit is rejected before it waits for the
 * database.
 */
@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("The Attribute API of a PDP id with a largest value for its attribute repository")
class AttributeApiValueLimitTests extends AttributeApiValueLimitTestSupport {

    @BeforeAll
    static void nameLargestValue() throws IOException {
        nameRepository("""
                {"type": "redis", "host": "localhost", "port": 1, "maxValueBytes": %d}""".formatted(MAX_VALUE_BYTES));
    }

    @Test
    @DisplayName("a write of a value one byte over the largest value is refused with a problem detail of 413")
    void whenValueOneByteOverLargestThenRefusedWith413() {
        // The text of a text value for the database is its tag, two quotes and the text.
        val overLimit = "x".repeat(MAX_VALUE_BYTES + 1 - 3);
        await().atMost(WAIT).untilAsserted(() -> write(overLimit).andExpect(problemDetail(HttpStatus.CONTENT_TOO_LARGE,
                AttributeApiService.ERROR_VALUE_TOO_LARGE.formatted(MAX_VALUE_BYTES))));
    }
}
