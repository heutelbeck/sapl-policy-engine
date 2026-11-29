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

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Timestamps of policies")
class TimestampReaderTests {

    private static final TextValue CERTIFICATE = Value.of("""
            -----BEGIN CERTIFICATE-----
            MIIBQzCB9qADAgECAgEHMAUGAytlcDAyMRIwEAYDVQQKDAlTQVBMIFRlc3QxHDAa
            BgNVBAMME2VkMjU1MTkuZXhhbXBsZS5jb20wIBcNMjUwMzAxMDAwMDAwWhgPOTk5
            OTEyMzEyMzU5NTlaMDIxEjAQBgNVBAoMCVNBUEwgVGVzdDEcMBoGA1UEAwwTZWQy
            NTUxOS5leGFtcGxlLmNvbTAqMAUGAytlcAMhAFJWpz6q7HpC513fZ+rDV7QYid/R
            IkqzcH5injW18cSLoy8wLTAMBgNVHRMEBTADAQH/MB0GA1UdDgQWBBQDLcB06W9i
            e30FmzulFZzb0iY9SjAFBgMrZXADQQDdtsVV1JbYnApNRutJLMQoS+ZXh8d+Fixa
            D4DBb+7BeBnAcwIDwEFwJQvwKvidvZDvVIXUNQubztO9OTVJ8M4D
            -----END CERTIFICATE-----
            """);

    @DisplayName("All functions read the same timestamps")
    @ParameterizedTest(name = "\"{0}\"")
    @CsvSource(delimiter = '|', textBlock = """
            # input | RFC 3339 | instant, empty when unreadable | certificate valid, empty when unreadable
            '2016-12-31T23:59:60Z' | true | 2016-12-31T23:59:59Z | false
            '2016-12-31T23:59:60.5Z' | true | 2016-12-31T23:59:59.500Z | false
            '2016-12-31T23:59:60.0Z' | true | 2016-12-31T23:59:59Z | false
            '2016-12-31T23:59:60.999999999Z' | true | 2016-12-31T23:59:59.999999999Z | false
            '2016-12-31T23:59:60+00:00' | true | 2016-12-31T23:59:59Z | false
            '2016-12-31T23:59:60-00:00' | true | 2016-12-31T23:59:59Z | false
            '2017-01-01T00:59:60+01:00' | true | 2016-12-31T23:59:59Z | false
            '2017-01-01T00:59:60.5+01:00' | true | 2016-12-31T23:59:59.500Z | false
            '2016-12-31T18:59:60-05:00' | true | 2016-12-31T23:59:59Z | false
            '2017-01-01T05:29:60.5+05:30' | true | 2016-12-31T23:59:59.500Z | false
            '2016-12-31T23:59:60+01:00' | false |  |
            '2016-12-31T23:59:60+18:00' | false |  |
            '2016-12-31T22:59:60Z' | false |  |
            '2016-12-31T23:58:60Z' | false |  |
            '2021-11-08T12:00:60Z' | false |  |
            '2021-06-30T23:59:60Z' | true | 2021-06-30T23:59:59Z | false
            '2021-03-31T23:59:60Z' | true | 2021-03-31T23:59:59Z | false
            '2021-11-08T23:59:60Z' | true | 2021-11-08T23:59:59Z | false
            '2021-11-08T23:59:60.5Z' | true | 2021-11-08T23:59:59.500Z | false
            '2021-11-08T00:59:60+01:00' | true | 2021-11-07T23:59:59Z | false
            '2016-02-30T23:59:60Z' | false |  |
            '2016-12-31T23:59:61Z' | false |  |
            '2016-12-31T23:60:00Z' | false |  |
            '2016-12-31t23:59:60z' | true | 2016-12-31T23:59:59Z | false
            '2016-12-31t23:59:60.5z' | true | 2016-12-31T23:59:59.500Z | false
            '2021-11-08t12:00:00z' | true | 2021-11-08T12:00:00Z | false
            '2021-11-08t12:00:00+01:00' | true | 2021-11-08T11:00:00Z | false
            '2021-11-08T24:00:00Z' | false |  |
            '2021-11-08T24:00:00.000Z' | false |  |
            '2021-11-08T24:00:01Z' | false |  |
            '2021-11-08T24:00:00+01:00' | false |  |
            '2021-02-29T24:00:00Z' | false |  |
            '9999-12-31T23:59:59.999999999Z' | true | 9999-12-31T23:59:59.999999999Z | false
            '9999-12-31T23:59:60Z' | true | 9999-12-31T23:59:59Z | true
            '9999-12-31T24:00:00Z' | false |  |
            '10000-01-01T00:00:00Z' | false |  |
            '+10000-01-01T00:00:00Z' | false |  |
            '+10000-12-31T23:59:60Z' | false |  |
            '-0001-12-31T23:59:60Z' | false | -0001-12-31T23:59:59Z |
            '+1000000000-12-31T23:59:60Z' | false |  |
            '+1000000000-12-31T23:59:59Z' | false |  |
            '2021-11-08T12:00:00.1234567890Z' | false |  |
            '2021-11-08T12:00:00.Z' | false |  |
            '2021-11-08T12:00:00,5Z' | false |  |
            '2021-11-08T12:00Z' | false |  |
            '2021-11-08T12:00:00+01' | false |  |
            '2021-11-08T12:00:00+0100' | false |  |
            '2021-11-08T12:00:00+01:00:30' | false |  |
            '2021-11-08T12:00:00+18:00' | true | 2021-11-07T18:00:00Z | false
            '2021-11-08T12:00:00+19:00' | false |  |
            '2021-11-08 12:00:00Z' | false |  |
            '2021-11-08T12:00:00' | false |  |
            '2021-11-08T12:00:00Z' | true | 2021-11-08T12:00:00Z | false
            '2021-11-08T12:00:00.5Z' | true | 2021-11-08T12:00:00.500Z | false
            '2021-11-08T12:00:00.123456789+05:30' | true | 2021-11-08T06:30:00.123456789Z | false
            '2021-11-08T12:00:00-18:00' | true | 2021-11-09T06:00:00Z | false
            '2021-11-08T12:00:00+18:01' | false |  |
            '2021-11-08T12:00:00-18:01' | false |  |
            '2021-11-08T12:00:00+05:60' | false |  |
            '2021-11-08T12:00:00-00:00' | true | 2021-11-08T12:00:00Z | false
            '2021-11-08T25:00:00Z' | false |  |
            '2021-11-08T12:60:00Z' | false |  |
            '2021-13-01T00:00:00Z' | false |  |
            '2021-00-01T00:00:00Z' | false |  |
            '2021-02-29T00:00:00Z' | false |  |
            '2020-02-29T00:00:00Z' | true | 2020-02-29T00:00:00Z | false
            '0000-01-01T00:00:00Z' | true | 0000-01-01T00:00:00Z | false
            '0000-02-29T12:00:00Z' | true | 0000-02-29T12:00:00Z | false
            '-0000-01-01T00:00:00Z' | false |  |
            '-000000-01-01T00:00:00Z' | false |  |
            '-0001-01-01T00:00:00Z' | false | -0001-01-01T00:00:00Z |
            '-000001-01-01T00:00:00Z' | false | -0001-01-01T00:00:00Z |
            '-00001-01-01T00:00:00Z' | false |  |
            '-9999-01-01T00:00:00Z' | false | -9999-01-01T00:00:00Z |
            '-9999-01-01T00:00:00+18:00' | false | -10000-12-31T06:00:00Z |
            '-009999-12-31T23:59:60Z' | false | -9999-12-31T23:59:59Z |
            '-10000-01-01T00:00:00Z' | false |  |
            '-010000-01-01T00:00:00Z' | false |  |
            '-0004-02-29T00:00:00Z' | false | -0004-02-29T00:00:00Z |
            '-0001-02-29T00:00:00Z' | false |  |
            '9999-12-31T23:59:59-18:00' | true | +10000-01-01T17:59:59Z | false
            '0000-01-01T00:00:00+18:00' | true | -0001-12-31T06:00:00Z | false
            '2021-11-08' | false | 2021-11-08T00:00:00Z |
            '-0001-12-31' | false | -0001-12-31T00:00:00Z |
            '-000001-12-31' | false | -0001-12-31T00:00:00Z |
            '-00001-12-31' | false |  |
            '-0000-12-31' | false |  |
            '+10000-01-01' | false |  |
            '10000-01-01' | false |  |
            '0000-01-01' | false | 0000-01-01T00:00:00Z |
            '2021-02-29' | false |  |
            '2021-2-01' | false |  |
            '2021-11-08T' | false |  |
            '2021-11-08Z' | false |  |
            '+2021-11-08T12:00:00Z' | false |  |
            ' 2021-11-08T12:00:00Z' | false |  |
            '2021-11-08T12:00:00Z ' | false |  |
            '2021-11-08T12:00:00 Z' | false |  |
            '2021-11-08T12:00:00ZZ' | false |  |
            '2021-11-08T12:00:00.5' | false |  |
            '2021-11-08T12:00:00[UTC]' | false |  |
            '2021-11-08T12:00:00Z[UTC]' | false |  |
            '20211108T120000Z' | false |  |
            '2021-11-08T1:00:00Z' | false |  |
            '2021-11-08T12:00:00+1:00' | false |  |
            '2021-11-08T12:00:00+aa:00' | false |  |
            '2021-11-08T12:00:0\u0663Z' | false |  |
            '\uFF12\uFF1021-11-08T12:00:00Z' | false |  |
            '2021-11-08t23:59:60.25-00:00' | true | 2021-11-08T23:59:59.250Z | false
            '2017-01-01T17:59:60+18:00' | true | 2016-12-31T23:59:59Z | false
            '2016-12-31T05:59:60.5-18:00' | true | 2016-12-31T23:59:59.500Z | false
            '1969-12-31T23:59:60Z' | true | 1969-12-31T23:59:59Z | false
            '1969-12-31T23:59:59.5Z' | true | 1969-12-31T23:59:59.500Z | false
            '2016-12-31T24:59:60+01:00' | false |  |
            '2021-11-08T12:00:99Z' | false |  |
            'nope' | false |  |
            '' | false |  |
            """)
    void whenTimestampIsReadThenAllFunctionsAgree(String input, boolean rfc3339, String instant,
            Boolean certificateValid) {
        val text = Value.of(input);

        assertThat(TemporalFunctionLibrary.validRFC3339(text)).as("validRFC3339").isEqualTo(Value.of(rfc3339));
        assertThat(TemporalFunctionLibrary.validUTC(text)).as("validUTC").isEqualTo(Value.of(instant != null));
        assertValueOrError(TemporalFunctionLibrary.plusNanos(text, Value.of(0)),
                instant == null ? null : Value.of(instant));
        assertValueOrError(X509FunctionLibrary.isValidAt(CERTIFICATE, text),
                certificateValid == null ? null : Value.of(certificateValid));
    }

    @Test
    void whenTimestampIsVeryLongThenItIsRefused() {
        val text = Value.of("2021-11-08T12:00:00." + "0".repeat(1_000_000) + "Z");

        assertThat(TemporalFunctionLibrary.validRFC3339(text)).isEqualTo(Value.FALSE);
        assertThat(TemporalFunctionLibrary.plusNanos(text, Value.of(0))).isInstanceOf(ErrorValue.class);
    }

    private static void assertValueOrError(Value actual, Value expected) {
        if (expected == null) {
            assertThat(actual).isInstanceOf(ErrorValue.class);
        } else {
            assertThat(actual).isEqualTo(expected);
        }
    }

}
