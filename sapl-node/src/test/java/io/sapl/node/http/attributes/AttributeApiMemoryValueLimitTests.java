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
import static io.sapl.node.http.ProblemDetailAssertions.problemDetail;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import lombok.val;

/**
 * The Attribute API of a node whose PDP id keeps its attribute values in the
 * instance volatile, in memory, with a largest value.
 */
@DirtiesContext
@SpringBootTest
@AutoConfigureMockMvc
@DisplayName("The Attribute API of a PDP id that keeps its attribute values in the instance volatile with a largest value")
class AttributeApiMemoryValueLimitTests extends AttributeApiValueLimitTestSupport {

    @DynamicPropertySource
    static void volatileLargestValue(DynamicPropertyRegistry registry) {
        registry.add(INSTANCES + "volatile.max-value-bytes", () -> MAX_VALUE_BYTES);
    }

    @Test
    @DisplayName("a write of a value one byte over the largest value is refused with 413, and one of the largest value is written with 204")
    void whenValueOneByteOverLargestThenRefusedWith413AndAtLargestWrittenWith204() throws Exception {
        // The text of a text value for the database is its tag, two quotes and the text.
        val atLimit = "x".repeat(MAX_VALUE_BYTES - 3);
        await().atMost(WAIT).untilAsserted(
                () -> write(VOLATILE, atLimit + "x").andExpect(problemDetail(HttpStatus.CONTENT_TOO_LARGE,
                        AttributeApiService.ERROR_VALUE_TOO_LARGE.formatted(MAX_VALUE_BYTES))));

        write(VOLATILE, atLimit).andExpect(status().isNoContent());
    }
}
