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

import io.sapl.api.model.*;
import io.sapl.functions.DefaultFunctionBroker;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("CidrFunctionLibrary")
class CidrFunctionLibraryTests {

    @Test
    void whenLoadedIntoBrokerThenNoError() {
        val functionBroker = new DefaultFunctionBroker();
        assertThatCode(() -> functionBroker.load(new CidrFunctionLibrary())).doesNotThrowAnyException();
    }

    @Test
    void containsMatchesWhenComparisonProductExceedsMaximumThenErrorBeforeParsing() {
        val cidrs = repeatedStringArray("not-parsed", 1001);
        val ips   = repeatedStringArray("also-not-parsed", 1000);

        val result = CidrFunctionLibrary.containsMatches(cidrs, ips);

        assertThat(result).isEqualTo(
                Value.error(CidrFunctionLibrary.ERROR_CIDR_MATCH_COMPARISONS_TOO_LARGE, 1_001_000, 1_000_000));
    }

    @Test
    void containsMatchesWhenMatchOutputExceedsMaximumThenError() {
        val cidrs = repeatedStringArray("0.0.0.0/0", 257);
        val ips   = repeatedStringArray("10.0.0.1", 256);

        val result = CidrFunctionLibrary.containsMatches(cidrs, ips);

        assertThat(result).isEqualTo(Value.error(CidrFunctionLibrary.ERROR_CIDR_MATCH_OUTPUT_EXCEEDS_MAXIMUM, 65535));
    }

    @Test
    void mergeWhenAddressCountExceedsMaximumThenError() {
        val result = CidrFunctionLibrary.merge(repeatedStringArray("192.168.1.0/24", 1001));

        assertThat(result).isEqualTo(Value.error(CidrFunctionLibrary.ERROR_ADDRESS_ARRAY_EXCEEDS_MAXIMUM, 1001, 1000));
    }

    @DisplayName("Address grammar")
    @ParameterizedTest(name = "Refused address: {0}")
    @ValueSource(strings = { "1.2.3.4/24/0", "1.2.3.4/0/0", "::1/128/0", "1.2.3.4 /0", "::1\t/0", "::ffff:1.2.3.4 /0",
            "", " ", "\t127.0.0.1", "127.0.0.1 ", "fe80::1%eth0", "fe80::1%", "1.2.3.4/255.255.255.0", "::1/ffff::",
            "1", "1.2", "1.2.3", "010.0.0.1", "1.2.3.04", "0x7f.0.0.1", "0b1.0.0.1", "1.2.3.4/008", "::1/064",
            "1.2.3.4/33", "::1/129", "1.2.3.4/", "1.2.3.4/+24", "1.2.3.4/-1", "1.2.3.4/24/1", "1.2.3.4/24.0",
            "20010db8000000000000000000000001", "4)+k&C#VzJ4br>0wv%Yp", "1.2.3.0-10", "-1.2.3.4", "1.2.3.*", "1.2.3._",
            "1.2.3.%", "*", "::ffff:010.0.0.1", "::ffff:1.2", "::ffff:0x1.2.3.4", "::ffff:0b1.2.3.4", "00000::1",
            "2001:db8::1::2", "256.1.2.3", "[::1]", "::/0128", "1.2.3.4/000", "::ffff:1.2.3.004" })
    void whenAddressUsesAnUnsupportedFormThenOperationsReturnAnError(String address) {
        assertThat(CidrFunctionLibrary.getNetworkAddress(Value.of(address)))
                .isEqualTo(Value.error(CidrFunctionLibrary.ERROR_INVALID_CIDR, address));
    }

    @Test
    void isPublicRoutableWhenInvalidIpThenReturnsError() {
        val result = CidrFunctionLibrary.isPublicRoutable(Value.of("invalid-ip"));

        assertThat(result).isEqualTo(Value.error(CidrFunctionLibrary.ERROR_INVALID_IP_ADDRESS, "invalid-ip"));
    }

    private static ArrayValue repeatedStringArray(String value, int count) {
        val builder = ArrayValue.builder();
        for (int i = 0; i < count; i++) {
            builder.add(Value.of(value));
        }
        return builder.build();
    }

}
