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
package io.sapl.functions.libraries;

import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Public routability follows the IANA address registries")
class CidrPublicRoutableTests {

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource({ "8.8.8.8, true", "10.0.0.1, false", "127.0.0.1, false", "169.254.1.1, false", "224.0.0.1, false",
            "192.0.2.1, false", "100.64.0.1, false", "198.18.0.1, false", "240.0.0.1, false", "255.255.255.255, false",
            "0.0.0.0, false", "192.0.0.8, false", "192.0.0.9, true", "192.0.0.10, true", "192.88.99.1, false",
            "192.31.196.1, true", "2606:4700::1, true", "::1, false", "fe80::1, false", "2001:db8::1, false",
            "fc00::1, false", "2001:3::1, true", "3fff::1, false", "64:ff9b::192.0.2.1, true", "64:ff9b:1::1, false",
            "100:0:0:1::1, false", "4000::1, false", "::, false", "ff02::1, false", "2002::1, false",
            "::ffff:8.8.8.8, false" })
    @DisplayName("A single address is public when its most specific allocation is globally reachable")
    void whenAddressIsClassifiedThenTheMostSpecificAllocationDecides(String address, boolean expected) {
        assertThat(CidrFunctionLibrary.isPublicRoutable((TextValue) Value.of(address))).isEqualTo(Value.of(expected));
    }

    @ParameterizedTest(name = "{0} is {1}")
    @CsvSource({ "1.0.0.0/8, true", "8.0.0.0/7, true", "8.0.0.0/6, false", "0.0.0.0/0, false", "::/0, false",
            "2001:1::2/127, true", "2000::/3, false", "2606:4700::/32, true", "192.0.0.8/31, false",
            "10.0.0.5/8, false", "8.8.8.8/8, true" })
    @DisplayName("A block is public only when every address in it is globally reachable")
    void whenBlockIsClassifiedThenEveryAddressMustBeGloballyReachable(String block, boolean expected) {
        assertThat(CidrFunctionLibrary.isPublicRoutable((TextValue) Value.of(block))).isEqualTo(Value.of(expected));
    }
}
