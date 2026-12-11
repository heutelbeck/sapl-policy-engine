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

import com.hivemq.client.mqtt.datatypes.MqttSharedTopicFilter;
import com.hivemq.client.mqtt.datatypes.MqttTopic;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;

import java.util.List;
import java.util.Optional;

import lombok.val;

/**
 * This sapl function library provides functions to check whether mqtt topics
 * are matching against mqtt topics which contain wildcards.
 */
@FunctionLibrary(name = MqttFunctionLibrary.NAME, description = MqttFunctionLibrary.DESCRIPTION, libraryDocumentation = MqttFunctionLibrary.DOCUMENTATION)
public class MqttFunctionLibrary {

    static final String NAME          = "mqtt";
    static final String DESCRIPTION   = "Functions for matching MQTT topics against wildcard patterns.";
    static final String DOCUMENTATION = """
            # MQTT Topic Matching

            Functions for matching MQTT topics against wildcard patterns, enabling
            topic-based access control for IoT and messaging systems.

            ## MQTT Wildcard Syntax

            - `+` matches exactly one topic level: `home/+/temperature` matches `home/kitchen/temperature`
            - `#` matches zero or more levels: `sensors/#` matches `sensors/floor1/room2/temp`

            A wildcard at the first level does not match a topic that begins with `$`, as MQTT 5.0
            section 4.7.2 rules: `#` and `+/broker/load` do not match `$SYS/broker/load`, and
            `$SYS/#` does.

            ## Access Control Patterns

            Restrict a client to topics within their assigned namespace:

            ```sapl
            policy "client can only publish to own topics"
            permit
                action == "publish";
                mqtt.isMatchingAllTopics("clients/" + subject.clientId + "/#", resource.topic);
            ```

            Allow subscription if at least one requested topic is in an allowed set:

            ```sapl
            policy "subscriber has partial access"
            permit
                action == "subscribe";
                mqtt.isMatchingAtLeastOneTopic("public/#", resource.topics);
            ```

            ## Resource Limits

            Topic arrays are capped at 32 entries and 8192 total UTF-8 bytes before
            any topic is parsed. This mirrors the default MQTT PIP topic filter
            limits and keeps policy evaluation bounded when request-controlled
            arrays are supplied.
            """;

    static final String ERROR_ALL_TOPICS_MUST_BE_TEXT      = "All topics must be text values.";
    static final String ERROR_MALFORMED_TOPIC              = "A topic is not a well-formed MQTT topic. It must be a non-empty string of at most 65535 UTF-8 bytes without null characters or unmatched UTF-16 surrogates.";
    static final String ERROR_TOPICS_MUST_BE_TEXT_OR_ARRAY = "The topics must be a text value or an array of text values.";
    static final String ERROR_TOPIC_CONTAINS_WILDCARD      = "The wildcard topic must not be matched against topics containing wildcards.";
    static final String ERROR_TOPIC_FILTERS_TOO_LARGE      = "MQTT topics exceed the limit of %d UTF-8 bytes.";
    static final String ERROR_TOPIC_FILTER_LIMIT_EXCEEDED  = "MQTT topic count %d exceeds the limit of %d.";
    static final String ERROR_WILDCARD_TOPIC_MUST_BE_TEXT  = "The wildcard topic must be a text value.";

    static final int MAX_TOPIC_FILTER_BYTES = 8_192;
    static final int MAX_TOPIC_FILTERS      = 32;

    private static final String       SYSTEM_TOPIC_PREFIX = "$";
    private static final List<String> WILDCARD_LEVELS     = List.of("#", "+");

    /**
     * This function checks whether all given mqtt topics are matching the wildcard
     * topic.
     *
     * @param wildcardTopic The mqtt topic containing the wildcard.
     * @param topics A single textual mqtt topic or an array of mqtt topics.
     * @return Return true when all given topics are matching the wildcard topic.
     */
    @Function(name = "isMatchingAllTopics", docs = """
            ```isMatchingAllTopics(Text wildcardTopic, Text|Array topics)```:
            Checks whether all ```topics``` match the wildcard ```wildcardTopic```.

            **Example with array:**
            ```sapl
            policy "allTopicsMatchMultilevelWildcardTopic"
            permit
              subject == "firstSubject";
              mqtt.isMatchingAllTopics(resource, ["first/second/third", "first/second/fourth"]);
            ```

            **Example with single topic:**
            ```sapl
            policy "topicMatchesMultilevelWildcardTopic"
            permit
              subject == "firstSubject";
              mqtt.isMatchingAllTopics(resource, "first/second/third");
            ```

            Topic arrays over 32 entries or 8192 total UTF-8 bytes return an error.
            """)
    public static Value isMatchingAllTopics(Value wildcardTopic, Value topics) {
        if (!(wildcardTopic instanceof TextValue wildcardText)) {
            return Value.error(ERROR_WILDCARD_TOPIC_MUST_BE_TEXT);
        }
        try {
            val mqttTopicFilter = MqttTopicFilter.of(wildcardText.value());

            return switch (topics) {
            case ArrayValue arrayTopics -> isMatchingAllTopicsInArray(mqttTopicFilter, arrayTopics);
            case TextValue textTopic    -> isMatchingSingleTopic(mqttTopicFilter, textTopic);
            default                     -> Value.error(ERROR_TOPICS_MUST_BE_TEXT_OR_ARRAY);
            };
        } catch (IllegalArgumentException | NullPointerException e) {
            return Value.error(ERROR_MALFORMED_TOPIC);
        }
    }

    /**
     * This function checks whether at least one of the given mqtt topics is
     * matching the wildcard topic.
     *
     * @param wildcardTopic The mqtt topic containing the wildcard.
     * @param topics A single textual mqtt topic or an array of mqtt topics.
     * @return Return true when at least one topic is matching the wildcard topic.
     */
    @Function(name = "isMatchingAtLeastOneTopic", docs = """
            ```mqtt.isMatchingAtLeastOneTopic(Text wildcardTopic, Text|Array topics)```
            Checks whether at least one topic in ```topics``` matches the wildcard ```wildcardTopic```.

            **Example with array:**
            ```sapl
            policy "atLeastOneTopicMatchesMultilevelWildcardTopic"
            permit
              subject == "secondSubject";
              mqtt.isMatchingAtLeastOneTopic(resource, ["first/second/third", "first/third"]);
            ```

            **Example with single topic:**
            ```sapl
            policy "topicMatchesMultilevelWildcardTopic"
            permit
              subject == "secondSubject";
              mqtt.isMatchingAtLeastOneTopic(resource, "first/second/third");
            ```

            Topic arrays over 32 entries or 8192 total UTF-8 bytes return an error.
            """)
    public static Value isMatchingAtLeastOneTopic(Value wildcardTopic, Value topics) {
        if (!(wildcardTopic instanceof TextValue wildcardText)) {
            return Value.error(ERROR_WILDCARD_TOPIC_MUST_BE_TEXT);
        }
        try {
            val mqttTopicFilter = MqttTopicFilter.of(wildcardText.value());

            return switch (topics) {
            case ArrayValue arrayTopics -> isMatchingAtLeastOneTopicInArray(mqttTopicFilter, arrayTopics);
            case TextValue textTopic    -> isMatchingSingleTopic(mqttTopicFilter, textTopic);
            default                     -> Value.error(ERROR_TOPICS_MUST_BE_TEXT_OR_ARRAY);
            };
        } catch (IllegalArgumentException | NullPointerException e) {
            return Value.error(ERROR_MALFORMED_TOPIC);
        }
    }

    private static Value isMatchingSingleTopic(MqttTopicFilter mqttTopicFilter, TextValue topic) {
        if (MqttTopicFilter.of(topic.value()).containsWildcards()) {
            return Value.error(ERROR_TOPIC_CONTAINS_WILDCARD);
        }
        val mqttTopic = MqttTopic.of(topic.value());
        return Value.of(matches(mqttTopicFilter, mqttTopic));
    }

    private static Value isMatchingAllTopicsInArray(MqttTopicFilter mqttTopicFilter, ArrayValue topics) {
        val limitError = topicArrayLimitError(topics);
        if (limitError.isPresent()) {
            return limitError.get();
        }
        for (val topicValue : topics) {
            val topic = (TextValue) topicValue;
            if (MqttTopicFilter.of(topic.value()).containsWildcards()) {
                return Value.error(ERROR_TOPIC_CONTAINS_WILDCARD);
            }
            val mqttTopic = MqttTopic.of(topic.value());
            if (!matches(mqttTopicFilter, mqttTopic)) {
                return Value.FALSE;
            }
        }
        return Value.TRUE;
    }

    private static Value isMatchingAtLeastOneTopicInArray(MqttTopicFilter mqttTopicFilter, ArrayValue topics) {
        val limitError = topicArrayLimitError(topics);
        if (limitError.isPresent()) {
            return limitError.get();
        }
        for (val topicValue : topics) {
            val topic = (TextValue) topicValue;
            if (MqttTopicFilter.of(topic.value()).containsWildcards()) {
                return Value.error(ERROR_TOPIC_CONTAINS_WILDCARD);
            }
            val mqttTopic = MqttTopic.of(topic.value());
            if (matches(mqttTopicFilter, mqttTopic)) {
                return Value.TRUE;
            }
        }
        return Value.FALSE;
    }

    // MQTT 5.0 section 4.7.2: a topic filter that begins with a wildcard does
    // not match a topic that begins with $.
    private static boolean matches(MqttTopicFilter mqttTopicFilter, MqttTopic mqttTopic) {
        val isSystemTopic = mqttTopic.toString().startsWith(SYSTEM_TOPIC_PREFIX);
        return !(isSystemTopic && beginsWithWildcard(mqttTopicFilter)) && mqttTopicFilter.matches(mqttTopic);
    }

    private static boolean beginsWithWildcard(MqttTopicFilter mqttTopicFilter) {
        if (mqttTopicFilter instanceof MqttSharedTopicFilter shared) {
            return beginsWithWildcard(shared.getTopicFilter());
        }
        return WILDCARD_LEVELS.contains(mqttTopicFilter.getLevels().get(0));
    }

    private static Optional<Value> topicArrayLimitError(ArrayValue topics) {
        if (topics.size() > MAX_TOPIC_FILTERS) {
            return Optional
                    .of(Value.error(ERROR_TOPIC_FILTER_LIMIT_EXCEEDED.formatted(topics.size(), MAX_TOPIC_FILTERS)));
        }
        long totalBytes = 0L;
        for (val topicValue : topics) {
            if (!(topicValue instanceof TextValue topic)) {
                return Optional.of(Value.error(ERROR_ALL_TOPICS_MUST_BE_TEXT));
            }
            totalBytes += utf8ByteCount(topic.value());
            if (totalBytes > MAX_TOPIC_FILTER_BYTES) {
                return Optional.of(Value.error(ERROR_TOPIC_FILTERS_TOO_LARGE.formatted(MAX_TOPIC_FILTER_BYTES)));
            }
        }
        return Optional.empty();
    }

    private static long utf8ByteCount(String text) {
        long bytes = 0L;
        var  index = 0;
        while (index < text.length()) {
            val codePoint = text.codePointAt(index);
            if (codePoint <= 0x7F) {
                bytes++;
            } else if (codePoint <= 0x7FF) {
                bytes += 2L;
            } else if (codePoint <= 0xFFFF) {
                bytes += 3L;
            } else {
                bytes += 4L;
            }
            index += Character.charCount(codePoint);
        }
        return bytes;
    }
}
