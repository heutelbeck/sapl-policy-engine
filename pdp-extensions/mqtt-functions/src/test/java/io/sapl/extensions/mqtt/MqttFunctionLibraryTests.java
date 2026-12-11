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
package io.sapl.extensions.mqtt;

import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.Value;
import lombok.val;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

class MqttFunctionLibraryTests {

    @ParameterizedTest
    @ValueSource(strings = { "first/second/#", "first/+/third", "first/second/third" })
    void when_allTopicsShouldMatchAndMatching_then_returnTrue(String wildcardTopicString) {
        var wildcardTopic = Value.of(wildcardTopicString);
        var matchingTopic = Value.of("first/second/third");

        var result = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, matchingTopic);

        assertThat(result).isEqualTo(Value.TRUE);
    }

    private static Stream<Arguments> paramsForTestAllTopicsShouldMatchAndTopicArrayMatchesWildcard() {
        return Stream.of(arguments("first/second/#", "first/second/fourth"),
                arguments("first/+/third", "first/fourth/third"),
                arguments("first/+/third/#", "first/last/third/fourth"));
    }

    @ParameterizedTest
    @MethodSource("paramsForTestAllTopicsShouldMatchAndTopicArrayMatchesWildcard")
    void when_allTopicsShouldMatchAndTopicArrayMatchesWildcard_then_returnTrue(String wildCardTopicString,
            String secondMatchingTopic) {
        var wildcardTopic  = Value.of(wildCardTopicString);
        var matchingTopics = Value.ofArray(Value.of("first/second/third"), Value.of(secondMatchingTopic));

        var result = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, matchingTopics);

        assertThat(result).isEqualTo(Value.TRUE);
    }

    private static Stream<Arguments> paramsForTestAllTopicsShouldMatchAndSingleTopicDoesNotMatch() {
        return Stream.of(arguments("first/second/#", "first/third"), arguments("first/+/third", "first/third"),
                arguments("first/+/third/#", "first/third/fourth"));
    }

    @ParameterizedTest
    @MethodSource("paramsForTestAllTopicsShouldMatchAndSingleTopicDoesNotMatch")
    void when_allTopicsShouldMatchAndSingleTopicDoesNotMatch_then_returnFalse(String wildcardTopicString,
            String secondMatchingTopic) {
        var wildcardTopic  = Value.of(wildcardTopicString);
        var matchingTopics = Value.ofArray(Value.of("first/second/third"), Value.of(secondMatchingTopic));

        var result = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, matchingTopics);

        assertThat(result).isEqualTo(Value.FALSE);
    }

    @Test
    void when_allTopicsShouldMatchButSpecifiedAWildcardInTopicToMatch_then_returnError() {
        var wildcardTopic = Value.of("first/second/#");
        var matchingTopic = Value.of("first/second/third/#");

        var result = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, matchingTopic);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @Test
    void when_allTopicsShouldMatchButSpecifiedAWildcardInTopicsToMatch_then_returnError() {
        var wildcardTopic  = Value.of("first/second/#");
        var matchingTopics = Value.ofArray(Value.of("first/second/third"), Value.of("first/second/+/fourth"));

        var result = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, matchingTopics);

        assertThat(result).isInstanceOf(ErrorValue.class);
    }

    @ParameterizedTest
    @ValueSource(strings = { "first/second/#", "first/+/third", "first/second/third" })
    void when_atLeastOneTopicShouldMatchAndMatching_then_returnTrue(String wildcardTopicString) {
        var wildcardTopic = Value.of(wildcardTopicString);
        var matchingTopic = Value.of("first/second/third");

        var result = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, matchingTopic);

        assertThat(result).isEqualTo(Value.TRUE);
    }

    private static Stream<Arguments> paramsForTestAtLeastOneTopicShouldMatch() {
        return Stream.of(arguments("first/second/#", "first/second/fourth"),
                arguments("first/+/third", "first/fourth/third"), arguments("first/second/#", "first/third"),
                arguments("first/+/third", "first/third"), arguments("first/+/third/#", "first/third/fourth"));
    }

    @ParameterizedTest
    @MethodSource("paramsForTestAtLeastOneTopicShouldMatch")
    void when_atLeastOneTopicShouldMatch_then_returnTrue(String wildcardTopicString, String secondMatchingTopic) {
        var wildcardTopic  = Value.of(wildcardTopicString);
        var matchingTopics = Value.ofArray(Value.of("first/second/third"), Value.of(secondMatchingTopic));

        var result = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, matchingTopics);

        assertThat(result).isEqualTo(Value.TRUE);
    }

    private static Stream<Arguments> paramsForTestAtLeastOneTopicShouldMatchNoTopicMatches() {
        return Stream.of(arguments("first/second/#", "first/fourth", "first/third"),
                arguments("first/+/third", "first/third", "first/second/third/fourth"),
                arguments("first/+/third/#", "first/second/fourth/third", "first/third/fourth"));
    }

    @ParameterizedTest
    @MethodSource("paramsForTestAtLeastOneTopicShouldMatchNoTopicMatches")
    void when_atLeastOneTopicShouldMatchNoTopicMatches_then_returnFalse(String wildcardTopicString,
            String firstMatchingTopic, String secondMatchingTopic) {
        var wildcardTopic  = Value.of(wildcardTopicString);
        var matchingTopics = Value.ofArray(Value.of(firstMatchingTopic), Value.of(secondMatchingTopic));

        var result = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, matchingTopics);

        assertThat(result).isEqualTo(Value.FALSE);
    }

    @Test
    void when_atLeastOneTopicShouldMatchWithSingleAndMultiLevelWildcardAndSingleTopicIsMatching_then_returnTrue() {
        var wildcardTopic  = Value.of("first/+/third/#");
        var matchingTopics = Value.ofArray(Value.of("first/second/third"), Value.of("first/third/fourth"));

        var result = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, matchingTopics);

        assertThat(result).isEqualTo(Value.TRUE);
    }

    @Nested
    @DisplayName("Malformed topic strings yield a domain error rather than throwing")
    class MalformedTopicHandling {

        private static final String EMPTY = "";
        // NUL is the U+0000 character, written as an escape to keep the source
        // ASCII-clean.
        private static final String EMBED_NUL = "first/second\u0000/third";

        @ParameterizedTest(name = "wildcard \"{0}\" yields an error value")
        @ValueSource(strings = { EMPTY, EMBED_NUL })
        void when_wildcardTopicIsMalformed_then_returnError(String malformedWildcard) {
            var wildcardTopic = Value.of(malformedWildcard);
            var topic         = Value.of("first/second/third");

            var resultAll        = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, topic);
            var resultAtLeastOne = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, topic);

            assertThat(resultAll).isInstanceOf(ErrorValue.class);
            assertThat(resultAtLeastOne).isInstanceOf(ErrorValue.class);
        }

        @ParameterizedTest(name = "single topic \"{0}\" yields an error value")
        @ValueSource(strings = { EMPTY, EMBED_NUL })
        void when_singleTopicIsMalformed_then_returnError(String malformedTopic) {
            var wildcardTopic = Value.of("first/#");
            var topic         = Value.of(malformedTopic);

            var resultAll        = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, topic);
            var resultAtLeastOne = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, topic);

            assertThat(resultAll).isInstanceOf(ErrorValue.class);
            assertThat(resultAtLeastOne).isInstanceOf(ErrorValue.class);
        }

        @ParameterizedTest(name = "array topic \"{0}\" yields an error value")
        @ValueSource(strings = { EMPTY, EMBED_NUL })
        void when_topicInArrayIsMalformed_then_returnError(String malformedTopic) {
            var wildcardTopic = Value.of("first/#");
            var topics        = Value.ofArray(Value.of(malformedTopic), Value.of("first/second"));

            var resultAll        = MqttFunctionLibrary.isMatchingAllTopics(wildcardTopic, topics);
            var resultAtLeastOne = MqttFunctionLibrary.isMatchingAtLeastOneTopic(wildcardTopic, topics);

            assertThat(resultAll).isInstanceOf(ErrorValue.class);
            assertThat(resultAtLeastOne).isInstanceOf(ErrorValue.class);
        }
    }

    @Nested
    @DisplayName("Topics that begin with $ are matched as MQTT 5.0 section 4.7.2 rules")
    class TopicsThatBeginWithADollarSign {

        static List<Arguments> filtersAndSystemTopics() {
            return List.of(
                    arguments("a multi-level wildcard alone does not match a $ topic", "#", "$SYS/broker/load", false),
                    arguments("a leading single-level wildcard does not match a $ topic", "+/broker/load",
                            "$SYS/broker/load", false),
                    arguments("a leading wildcard of a shared subscription does not match a $ topic", "$share/group/#",
                            "$SYS/broker/load", false),
                    arguments("a filter that names the $ level matches below it", "$SYS/#", "$SYS/broker/load", true),
                    arguments("a wildcard after the $ level matches", "$SYS/+/load", "$SYS/broker/load", true),
                    arguments("a multi-level wildcard alone still matches every other topic", "#", "first/second",
                            true));
        }

        @MethodSource("filtersAndSystemTopics")
        @ParameterizedTest(name = "{0}: {1} and {2}")
        @DisplayName("a single topic matches in both functions as MQTT rules")
        void whenSingleTopicIsMatchedThenBothFunctionsFollowMqtt(String description, String filter, String topic,
                boolean expected) {
            val all        = MqttFunctionLibrary.isMatchingAllTopics(Value.of(filter), Value.of(topic));
            val atLeastOne = MqttFunctionLibrary.isMatchingAtLeastOneTopic(Value.of(filter), Value.of(topic));

            assertThat(List.of(all, atLeastOne)).containsOnly(Value.of(expected));
        }

        @Test
        @DisplayName("an array with a $ topic does not match a leading wildcard as a whole, and its other topic does")
        void whenArrayHoldsSystemTopicThenOnlyTheOtherTopicMatchesLeadingWildcard() {
            val topics     = Value.ofArray(Value.of("$SYS/broker/load"), Value.of("first/second"));
            val all        = MqttFunctionLibrary.isMatchingAllTopics(Value.of("#"), topics);
            val atLeastOne = MqttFunctionLibrary.isMatchingAtLeastOneTopic(Value.of("#"), topics);

            assertThat(List.of(all, atLeastOne)).containsExactly(Value.FALSE, Value.TRUE);
        }

        @Test
        @DisplayName("an array of $ topics alone matches no leading wildcard")
        void whenArrayHoldsOnlySystemTopicsThenNoLeadingWildcardMatches() {
            val topics     = Value.ofArray(Value.of("$SYS/broker/load"), Value.of("$internal/state"));
            val atLeastOne = MqttFunctionLibrary.isMatchingAtLeastOneTopic(Value.of("#"), topics);

            assertThat(atLeastOne).isEqualTo(Value.FALSE);
        }
    }
}
