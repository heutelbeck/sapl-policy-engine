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
package io.sapl.extensions.attributerepository;

import static io.sapl.extensions.attributerepository.AttributeRepositoryInstances.VOLATILE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.Mockito.verify;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import io.sapl.attributes.repository.AttributeRepository;
import lombok.val;

@ExtendWith(MockitoExtension.class)
@DisplayName("AttributeRepositoryInstances")
class AttributeRepositoryInstancesTests {

    private static final String KUNDEA = "kundea";

    @Mock
    private AttributeRepository volatileRepository;

    @Mock
    private AttributeRepository kundea;

    @Test
    @DisplayName("Two instances of one name are refused")
    void whenNameGivenTwiceThenRefused() {
        val twice = List.of(new AttributeRepositoryInstance(KUNDEA, volatileRepository, PdpIds.ALL),
                new AttributeRepositoryInstance(KUNDEA, kundea, PdpIds.ALL));

        assertThatIllegalArgumentException()
                .isThrownBy(() -> new AttributeRepositoryInstances(twice, KUNDEA, ValueLimit.DEFAULT_MAX_VALUE_BYTES))
                .withMessage(AttributeRepositoryInstances.ERROR_DUPLICATE_INSTANCE.formatted(KUNDEA));
    }

    @Test
    @DisplayName("A default that names none of the instances is refused")
    void whenDefaultNamesNoInstanceThenRefused() {
        val instances = List.of(new AttributeRepositoryInstance(VOLATILE, volatileRepository, PdpIds.ALL));

        assertThatIllegalArgumentException()
                .isThrownBy(
                        () -> new AttributeRepositoryInstances(instances, KUNDEA, ValueLimit.DEFAULT_MAX_VALUE_BYTES))
                .withMessage(AttributeRepositoryInstances.ERROR_DEFAULT_NOT_AN_INSTANCE.formatted(KUNDEA));
    }

    @Test
    @DisplayName("Closing the instances closes the repository of each, and only the repository of volatile is the volatile one")
    void whenClosedThenTheRepositoryOfEveryInstanceClosed() {
        val instances = new AttributeRepositoryInstances(
                List.of(new AttributeRepositoryInstance(VOLATILE, volatileRepository, PdpIds.ALL),
                        new AttributeRepositoryInstance(KUNDEA, kundea, PdpIds.ALL)),
                VOLATILE, ValueLimit.DEFAULT_MAX_VALUE_BYTES);

        assertThat(instances).returns(true, all -> all.isVolatile(volatileRepository))
                .returns(false, all -> all.isVolatile(kundea))
                .returns(ValueLimit.DEFAULT_MAX_VALUE_BYTES, AttributeRepositoryInstances::volatileMaxValueBytes);
        instances.close();

        verify(volatileRepository).close();
        verify(kundea).close();
    }
}
