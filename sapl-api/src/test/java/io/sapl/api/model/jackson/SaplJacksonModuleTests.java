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
package io.sapl.api.model.jackson;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Month;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.pdp.*;
import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.pdp.configuration.PdpData;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@DisplayName("SAPL Jackson module")
class SaplJacksonModuleTests {

    // A mapper with the limits a document of values needs, as the PDP configures it.
    private static final JsonMapper WITH_VALUE_LIMITS = JsonMapper
            .builder(JsonFactory.builder().streamReadConstraints(ValueJsonMarshaller.STREAM_READ_CONSTRAINTS)
                    .streamWriteConstraints(ValueJsonMarshaller.STREAM_WRITE_CONSTRAINTS).build())
            .addModule(new SaplJacksonModule()).build();

    private static JsonMapper mapper;

    @BeforeAll
    static void setup() {
        mapper = JsonMapper.builder().addModule(new SaplJacksonModule()).build();
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("valueSerializationCases")
    @DisplayName("when serializing value then produces expected json")
    void whenSerializingValueThenProducesExpectedJson(Value value, String expectedJson) throws JacksonException {
        val json = mapper.writeValueAsString(value);
        assertThat(json).isEqualTo(expectedJson);
    }

    static Stream<Arguments> valueSerializationCases() {
        return Stream.of(arguments(Value.NULL, "null"), arguments(Value.TRUE, "true"), arguments(Value.FALSE, "false"),
                arguments(Value.of(42), "42"), arguments(Value.of(4.13), "4.13"),
                arguments(Value.of("eldritch"), "\"eldritch\""), arguments(Value.EMPTY_ARRAY, "[]"),
                arguments(Value.EMPTY_OBJECT, "{}"),
                arguments(Value.ofArray(Value.of(1), Value.of(2), Value.of(3)), "[1,2,3]"),
                arguments(Value.ofObject(Map.of("cultist", Value.of("Wilbur"))), "{\"cultist\":\"Wilbur\"}"));
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("valueDeserializationCases")
    @DisplayName("when deserializing json then produces expected value")
    void whenDeserializingJsonThenProducesExpectedValue(String json, Value expectedValue) throws JacksonException {
        val value = mapper.readValue(json, Value.class);
        assertThat(value).isEqualTo(expectedValue);
    }

    static Stream<Arguments> valueDeserializationCases() {
        return Stream.of(arguments("null", Value.NULL), arguments("true", Value.TRUE), arguments("false", Value.FALSE),
                arguments("42", Value.of(42)), arguments("4.13", Value.of(4.13)),
                arguments("\"necronomicon\"", Value.of("necronomicon")), arguments("[]", Value.EMPTY_ARRAY),
                arguments("{}", Value.EMPTY_OBJECT),
                arguments("[1,2,3]", Value.ofArray(Value.of(1), Value.of(2), Value.of(3))),
                arguments("{\"tome\":\"forbidden\"}", Value.ofObject(Map.of("tome", Value.of("forbidden")))));
    }

    @ParameterizedTest(name = "{0} is rejected")
    @ValueSource(strings = { "1E1000000000", "1E9999999999" })
    @DisplayName("A number without a representation in the value model is rejected")
    void whenNumberHasNoRepresentationThenRejected(String json) {
        assertThatThrownBy(() -> mapper.readValue(json, Value.class)).isInstanceOf(JacksonException.class);
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("nonSerializableValueCases")
    @DisplayName("when serializing non serializable value then throws exception")
    void whenSerializingNonSerializableValueThenThrowsException(Value value) {
        val writeJson = (ThrowingCallable) () -> mapper.writeValueAsString(value);

        assertThatThrownBy(writeJson).isInstanceOf(IllegalArgumentException.class);
    }

    static Stream<Value> nonSerializableValueCases() {
        return Stream.of(Value.UNDEFINED, Value.error("The stars are not rp."));
    }

    @Test
    @DisplayName("when a value is nested as deep as the value model allows then it is written and read back")
    void whenValueIsNestedToTheLimitThenItIsWrittenAndReadBack() {
        val value = nestedInArrays(ValueJsonMarshaller.MAX_DEPTH);

        assertThat(WITH_VALUE_LIMITS.readValue(WITH_VALUE_LIMITS.writeValueAsString(value), Value.class))
                .isEqualTo(value);
    }

    @Test
    @DisplayName("when a value is nested deeper than the value model allows then writing it is refused")
    void whenValueIsNestedBeyondTheLimitThenWritingIsRefused() {
        val value = nestedInArrays(ValueJsonMarshaller.MAX_DEPTH + 1);

        val writeJson = (ThrowingCallable) () -> WITH_VALUE_LIMITS.writeValueAsString(value);

        assertThatThrownBy(writeJson).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueDeserializer.ERROR_NESTED_TOO_DEEPLY.formatted(ValueJsonMarshaller.MAX_DEPTH));
    }

    private static Value nestedInArrays(int depth) {
        Value value = Value.of(7);
        for (var level = 0; level < depth; level++) {
            value = Value.ofArray(value);
        }
        return value;
    }

    @Test
    @DisplayName("when serializing array with undefined then throws exception")
    void whenSerializingArrayWithUndefinedThenThrowsException() {
        val array = Value.ofArray(Value.of("visible"), Value.UNDEFINED, Value.of("also visible"));

        val writeJson = (ThrowingCallable) () -> mapper.writeValueAsString(array);

        assertThatThrownBy(writeJson).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueSerializer.ERROR_CANNOT_SERIALIZE_UNDEFINED);
    }

    @Test
    @DisplayName("when serializing object with undefined then throws exception")
    void whenSerializingObjectWithUndefinedThenThrowsException() {
        val object = Value.ofObject(
                Map.of("name", Value.of("Cthulhu"), "location", Value.UNDEFINED, "status", Value.of("dreaming")));

        val writeJson = (ThrowingCallable) () -> mapper.writeValueAsString(object);

        assertThatThrownBy(writeJson).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(ValueSerializer.ERROR_CANNOT_SERIALIZE_UNDEFINED);
    }

    @Test
    @DisplayName("when round tripping complex value then value is preserved")
    void whenRoundTrippingComplexValueThenValueIsPreserved() throws JacksonException {
        val original = Value.ofObject(Map.of("investigator", Value.of("Herbert West"), "experiments",
                Value.ofArray(Value.of("reanimation"), Value.of("serum")), "success", Value.FALSE, "attempts",
                Value.of(17)));
        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, Value.class);
        assertThat(restored).isEqualTo(original);
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("simpleDecisionSerializationCases")
    @DisplayName("when serializing simple decision then only decision field included")
    void whenSerializingSimpleDecisionThenOnlyDecisionFieldIncluded(AuthorizationDecision decision, String expectedJson)
            throws JacksonException {
        val json = mapper.writeValueAsString(decision);
        assertThat(json).isEqualTo(expectedJson);
    }

    static Stream<Arguments> simpleDecisionSerializationCases() {
        return Stream.of(arguments(AuthorizationDecision.PERMIT, "{\"decision\":\"PERMIT\"}"),
                arguments(AuthorizationDecision.DENY, "{\"decision\":\"DENY\"}"),
                arguments(AuthorizationDecision.INDETERMINATE, "{\"decision\":\"INDETERMINATE\"}"),
                arguments(AuthorizationDecision.NOT_APPLICABLE, "{\"decision\":\"NOT_APPLICABLE\"}"));
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("decisionWithOptionalFieldsCases")
    @DisplayName("when serializing decision with optional fields then only present fields included")
    void whenSerializingDecisionWithOptionalFieldsThenOnlyPresentFieldsIncluded(AuthorizationDecision decision,
            List<String> expectedPresent, List<String> expectedAbsent) throws JacksonException {
        val json = mapper.writeValueAsString(decision);

        assertThat(json).contains("\"decision\":\"PERMIT\"");
        expectedPresent.forEach(field -> assertThat(json).contains(field));
        expectedAbsent.forEach(field -> assertThat(json).doesNotContain(field));
    }

    static Stream<Arguments> decisionWithOptionalFieldsCases() {
        val obligation  = Value.ofObject(Map.of("type", Value.of("log")));
        val advice      = Value.ofObject(Map.of("recommendation", Value.of("enable_2fa")));
        val resource    = Value.ofObject(Map.of("filtered", Value.TRUE));
        val obligations = new ArrayValue(List.of(obligation));
        val adviceArr   = new ArrayValue(List.of(advice));

        return Stream.of(
                arguments(new AuthorizationDecision(Decision.PERMIT, obligations, Value.EMPTY_ARRAY, Value.UNDEFINED),
                        List.of("\"obligations\"", "\"type\":\"log\""), List.of("\"advice\"", "\"resource\"")),
                arguments(new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, adviceArr, Value.UNDEFINED),
                        List.of("\"advice\"", "\"recommendation\""), List.of("\"obligations\"", "\"resource\"")),
                arguments(new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, resource),
                        List.of("\"resource\"", "\"filtered\":true"), List.of("\"obligations\"", "\"advice\"")),
                arguments(new AuthorizationDecision(Decision.PERMIT, obligations, adviceArr, resource),
                        List.of("\"obligations\"", "\"advice\"", "\"resource\""), List.of()));
    }

    @Test
    @DisplayName("when serializing authorization subscription then all fields serialized")
    void whenSerializingAuthorizationSubscriptionThenAllFieldsSerialized() throws JacksonException {
        val subscription = new AuthorizationSubscription(Value.of("investigator"), Value.of("read"),
                Value.of("necronomicon"), Value.ofObject(Map.of("location", Value.of("Miskatonic University"))),
                Value.EMPTY_OBJECT);
        val json         = mapper.writeValueAsString(subscription);

        assertThat(json).contains("\"subject\":\"investigator\"").contains("\"action\":\"read\"")
                .contains("\"resource\":\"necronomicon\"").contains("\"environment\"");
    }

    @Test
    @DisplayName("when deserializing authorization subscription then all fields restored")
    void whenDeserializingAuthorizationSubscriptionThenAllFieldsRestored() throws JacksonException {
        val json         = """
                {"subject":"cultist","action":"summon","resource":"shoggoth","environment":{"ritual":"complete"}}""";
        val subscription = mapper.readValue(json, AuthorizationSubscription.class);

        assertThat(subscription).satisfies(actual -> {
            assertThat(actual.subject()).isEqualTo(Value.of("cultist"));
            assertThat(actual.action()).isEqualTo(Value.of("summon"));
            assertThat(actual.resource()).isEqualTo(Value.of("shoggoth"));
            assertThat(actual.environment()).isEqualTo(Value.ofObject(Map.of("ritual", Value.of("complete"))));
        });
    }

    @Test
    @DisplayName("when round tripping authorization subscription then subscription preserved")
    void whenRoundTrippingAuthorizationSubscriptionThenSubscriptionPreserved() throws JacksonException {
        val original = new AuthorizationSubscription(
                Value.ofObject(Map.of("name", Value.of("Randolph Carter"), "role", Value.of("dreamer"))),
                Value.of("enter"), Value.of("dreamlands"), Value.UNDEFINED, Value.EMPTY_OBJECT);
        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, AuthorizationSubscription.class);

        // Environment becomes UNDEFINED after round-trip (not serialized), so compare
        // relevant fields
        assertThat(restored).satisfies(actual -> {
            assertThat(actual.subject()).isEqualTo(original.subject());
            assertThat(actual.action()).isEqualTo(original.action());
            assertThat(actual.resource()).isEqualTo(original.resource());
        });
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("invalidDecisionValueCases")
    @DisplayName("when deserializing decision with invalid value then reports input mismatch")
    void whenDeserializingDecisionWithInvalidValueThenReportsInputMismatch(String json) {
        val decode = (ThrowingCallable) () -> mapper.readValue(json, AuthorizationDecision.class);

        assertThatThrownBy(decode).isInstanceOf(JacksonException.class);
    }

    static Stream<Arguments> invalidDecisionValueCases() {
        return Stream.of(arguments("""
                {"decision":"BOGUS"}"""), arguments("""
                {"decision":"permit"}"""), arguments("""
                {"decision":null}"""));
    }

    @Test
    @DisplayName("when round tripping authorization decision then decision preserved")
    void whenRoundTrippingAuthorizationDecisionThenDecisionPreserved() throws JacksonException {
        val obligation = Value.ofObject(Map.of("type", Value.of("notify"), "target", Value.of("security")));
        val advice     = Value.ofObject(Map.of("suggestion", Value.of("Review access logs")));
        val resource   = Value.ofObject(Map.of("sanitized", Value.TRUE));
        val original   = new AuthorizationDecision(Decision.PERMIT, new ArrayValue(List.of(obligation)),
                new ArrayValue(List.of(advice)), resource);

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, AuthorizationDecision.class);

        assertThat(restored).isEqualTo(original);
    }

    @Test
    @DisplayName("when serializing identifiable subscription then contains id and subscription")
    void whenSerializingIdentifiableSubscriptionThenContainsIdAndSubscription() throws JacksonException {
        val subscription = new AuthorizationSubscription(Value.of("keeper"), Value.of("access"), Value.of("silver_key"),
                Value.UNDEFINED, Value.EMPTY_OBJECT);
        val identifiable = new IdentifiableAuthorizationSubscription("open-gate", subscription);
        val json         = mapper.writeValueAsString(identifiable);

        assertThat(json).contains("\"subscriptionId\":\"open-gate\"").contains("\"subscription\"")
                .contains("\"subject\":\"keeper\"");
    }

    @Test
    @DisplayName("when round tripping identifiable subscription then preserved")
    void whenRoundTrippingIdentifiableSubscriptionThenPreserved() throws JacksonException {
        val subscription = new AuthorizationSubscription(Value.of("deep_one"), Value.of("emerge"),
                Value.of("innsmouth_harbor"), Value.UNDEFINED, Value.EMPTY_OBJECT);
        val original     = new IdentifiableAuthorizationSubscription("emergence-request", subscription);

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, IdentifiableAuthorizationSubscription.class);

        assertThat(restored).satisfies(actual -> {
            assertThat(actual.subscriptionId()).isEqualTo(original.subscriptionId());
            assertThat(actual.subscription().subject()).isEqualTo(original.subscription().subject());
            assertThat(actual.subscription().action()).isEqualTo(original.subscription().action());
            assertThat(actual.subscription().resource()).isEqualTo(original.subscription().resource());
        });
    }

    @Test
    @DisplayName("when subscription id is explicit null then rejected not coerced to null string")
    void whenSubscriptionIdIsExplicitNullThenRejectedNotCoercedToNullString() {
        val json = """
                {"subscriptionId": null, "subscription": {"subject": "s", "action": "a", "resource": "r"}}""";

        val decode = (ThrowingCallable) () -> mapper.readValue(json, IdentifiableAuthorizationSubscription.class);

        assertThatThrownBy(decode).isInstanceOf(JacksonException.class);
    }

    @Test
    @DisplayName("when serializing identifiable decision then contains id and decision")
    void whenSerializingIdentifiableDecisionThenContainsIdAndDecision() throws JacksonException {
        val identifiable = new IdentifiableAuthorizationDecision("read-tome", AuthorizationDecision.PERMIT);
        val json         = mapper.writeValueAsString(identifiable);

        assertThat(json).contains("\"subscriptionId\":\"read-tome\"").contains("\"decision\"")
                .contains("\"decision\":\"PERMIT\"");
    }

    @Test
    @DisplayName("when round tripping identifiable decision then preserved")
    void whenRoundTrippingIdentifiableDecisionThenPreserved() throws JacksonException {
        val decision = new AuthorizationDecision(Decision.DENY, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED);
        val original = new IdentifiableAuthorizationDecision("forbidden-ritual", decision);

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, IdentifiableAuthorizationDecision.class);

        assertThat(restored).satisfies(actual -> {
            assertThat(actual.subscriptionId()).isEqualTo(original.subscriptionId());
            assertThat(actual.decision()).isEqualTo(original.decision());
        });
    }

    @Test
    @DisplayName("when serializing multi subscription then serializes as map")
    void whenSerializingMultiSubscriptionThenSerializesAsMap() throws JacksonException {
        val multiSubscription = new MultiAuthorizationSubscription()
                .addSubscription("read-necronomicon",
                        new AuthorizationSubscription(Value.of("scholar"), Value.of("read"), Value.of("necronomicon"),
                                Value.UNDEFINED, Value.EMPTY_OBJECT))
                .addSubscription("write-journal", new AuthorizationSubscription(Value.of("scholar"), Value.of("write"),
                        Value.of("research_journal"), Value.UNDEFINED, Value.EMPTY_OBJECT));

        val json = mapper.writeValueAsString(multiSubscription);

        assertThat(json).contains("\"read-necronomicon\"").contains("\"write-journal\"")
                .contains("\"subject\":\"scholar\"");
    }

    @ParameterizedTest(name = "ID {0}")
    @ValueSource(strings = { "null", "1", "true", "[]", "{}" })
    @DisplayName("A decision must identify its subscription with a JSON string")
    void whenDecisionIdIsNotAStringThenRejectIt(String id) {
        val json = """
                {"subscriptionId":%s,"decision":{"decision":"PERMIT"}}""".formatted(id);
        assertThatThrownBy(() -> mapper.readValue(json, IdentifiableAuthorizationDecision.class))
                .isInstanceOf(JacksonException.class)
                .hasMessageContaining(IdentifiableAuthorizationDecisionDeserializer.ERROR_INVALID_ID);
    }

    @Test
    @DisplayName("JSON lists subscriptions in insertion order")
    void whenSerializingMultiSubscriptionThenWriteMembersInInsertionOrder() {
        val subscriptions = new MultiAuthorizationSubscription()
                .addAuthorizationSubscription("b", "alice", "read", "file")
                .addAuthorizationSubscription("a", "alice", "write", "file");

        val json = mapper.writeValueAsBytes(subscriptions);

        assertThat(mapper.readTree(json).propertyNames()).containsExactly("b", "a");
    }

    @Test
    @DisplayName("when round tripping multi subscription then preserved")
    void whenRoundTrippingMultiSubscriptionThenPreserved() throws JacksonException {
        val original = new MultiAuthorizationSubscription()
                .addSubscription("enter-dunwich",
                        new AuthorizationSubscription(Value.of("traveler"), Value.of("enter"), Value.of("dunwich"),
                                Value.UNDEFINED, Value.EMPTY_OBJECT))
                .addSubscription("enter-arkham", new AuthorizationSubscription(Value.of("traveler"), Value.of("enter"),
                        Value.of("arkham"), Value.UNDEFINED, Value.EMPTY_OBJECT));

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, MultiAuthorizationSubscription.class);

        assertThat(restored.size()).isEqualTo(2);
        assertThat(restored.getSubscription("enter-dunwich").resource()).isEqualTo(Value.of("dunwich"));
        assertThat(restored.getSubscription("enter-arkham").resource()).isEqualTo(Value.of("arkham"));
    }

    @Test
    @DisplayName("when serializing multi decision then serializes as map")
    void whenSerializingMultiDecisionThenSerializesAsMap() throws JacksonException {
        val multiDecision = new MultiAuthorizationDecision();
        multiDecision.setDecision("read-tome", AuthorizationDecision.PERMIT);
        multiDecision.setDecision("burn-tome", AuthorizationDecision.DENY);

        val json = mapper.writeValueAsString(multiDecision);

        assertThat(json).contains("\"read-tome\"").contains("\"burn-tome\"").contains("\"decision\":\"PERMIT\"")
                .contains("\"decision\":\"DENY\"");
    }

    @Test
    @DisplayName("when round tripping multi decision then preserved")
    void whenRoundTrippingMultiDecisionThenPreserved() throws JacksonException {
        val original = new MultiAuthorizationDecision();
        original.setDecision("summon-byakhee", AuthorizationDecision.DENY);
        original.setDecision("dismiss-byakhee", AuthorizationDecision.PERMIT);

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, MultiAuthorizationDecision.class);

        assertThat(restored.size()).isEqualTo(2);
        assertThat(restored.getDecision("summon-byakhee")).isEqualTo(AuthorizationDecision.DENY);
        assertThat(restored.getDecision("dismiss-byakhee")).isEqualTo(AuthorizationDecision.PERMIT);
    }

    @Test
    @DisplayName("when round tripping multi decision with obligations then obligations preserved")
    void whenRoundTrippingMultiDecisionWithObligationsThenObligationsPreserved() throws JacksonException {
        val obligation = Value.ofObject(Map.of("type", Value.of("log_access")));
        val decision   = new AuthorizationDecision(Decision.PERMIT, new ArrayValue(List.of(obligation)),
                Value.EMPTY_ARRAY, Value.UNDEFINED);

        val original = new MultiAuthorizationDecision();
        original.setDecision("guarded-action", decision);

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, MultiAuthorizationDecision.class);

        assertThat(restored.getDecision("guarded-action").obligations()).hasSize(1);
        assertThat(restored.getDecision("guarded-action").obligations().getFirst()).isEqualTo(obligation);
    }

    @MethodSource("membersTwice")
    @ParameterizedTest(name = "{0}")
    @DisplayName("an object with a member twice is rejected, so that no member silently replaces another")
    void whenMemberTwiceThenRejected(String description, Class<?> type, String json, String member) {
        assertThatThrownBy(() -> mapper.readValue(json, type)).isInstanceOf(JacksonException.class)
                .extracting(error -> ((JacksonException) error).getOriginalMessage())
                .isEqualTo(MemberNames.ERROR_DUPLICATE_MEMBER.formatted(member));
    }

    static Stream<Arguments> membersTwice() {
        return Stream.of(arguments("a value", Value.class, """
                {"a": 1, "a": 2}""", "a"), arguments("a nested value", Value.class, """
                [{"b": {"a": 1, "a": 1}}]""", "a"), arguments("a subscription", AuthorizationSubscription.class, """
                {"subject": "alice", "action": "read", "resource": "file", "subject": "mallory"}""", "subject"),
                arguments("an identifiable subscription", IdentifiableAuthorizationSubscription.class, """
                        {"subscriptionId": "a", "subscriptionId": "b",
                         "subscription": {"subject": "alice", "action": "read", "resource": "file"}}""",
                        "subscriptionId"),
                arguments("a multi-subscription", MultiAuthorizationSubscription.class, """
                        {"read-tome": {"subject": "scholar", "action": "read", "resource": "necronomicon"},
                         "read-tome": {"subject": "scholar", "action": "read", "resource": "pnakotic"}}""",
                        "read-tome"),
                arguments("a multi-decision", MultiAuthorizationDecision.class, """
                        {"guarded-action": {"decision": "DENY"}, "guarded-action": {"decision": "PERMIT"}}""",
                        "guarded-action"),
                arguments("a decision", AuthorizationDecision.class, """
                        {"decision": "DENY", "decision": "PERMIT"}""", "decision"),
                arguments("an identifiable decision", IdentifiableAuthorizationDecision.class,
                        """
                                {"subscriptionId": "a", "decision": {"decision": "DENY"}, "decision": {"decision": "PERMIT"}}""",
                        "decision"),
                arguments("a combining algorithm", CombiningAlgorithm.class, """
                        {"votingMode": "UNIQUE", "defaultDecision": "DENY", "errorHandling": "PROPAGATE",
                         "defaultDecision": "PERMIT"}""", "defaultDecision"),
                arguments("a PDP configuration", PDPConfiguration.class,
                        """
                                {"pdpId": "a", "configurationId": "c", "pdpId": "b",
                                 "combiningAlgorithm": {"votingMode": "UNIQUE", "defaultDecision": "DENY", "errorHandling": "PROPAGATE"}}""",
                        "pdpId"),
                arguments("the variables of a PDP configuration", PDPConfiguration.class,
                        """
                                {"pdpId": "a", "configurationId": "c", "variables": {"x": 1, "x": 2},
                                 "combiningAlgorithm": {"votingMode": "UNIQUE", "defaultDecision": "DENY", "errorHandling": "PROPAGATE"}}""",
                        "x"));
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("combiningAlgorithmSerializationCases")
    @DisplayName("when serializing combining algorithm then produces object format")
    void whenSerializingCombiningAlgorithmThenProducesObjectFormat(CombiningAlgorithm algorithm, String expectedJson)
            throws JacksonException {
        val json = mapper.writeValueAsString(algorithm);
        assertThat(json).isEqualTo(expectedJson);
    }

    static Stream<Arguments> combiningAlgorithmSerializationCases() {
        return Stream.of(
                arguments(new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY, ErrorHandling.ABSTAIN),
                        """
                                {"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"ABSTAIN"}"""),
                arguments(
                        new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                                ErrorHandling.ABSTAIN),
                        """
                                {"votingMode":"PRIORITY_PERMIT","defaultDecision":"PERMIT","errorHandling":"ABSTAIN"}"""),
                arguments(new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE),
                        """
                                {"votingMode":"UNIQUE","defaultDecision":"ABSTAIN","errorHandling":"PROPAGATE"}"""));
    }

    @ParameterizedTest(name = "{index}")
    @MethodSource("combiningAlgorithmDeserializationCases")
    @DisplayName("when deserializing combining algorithm then parses object format")
    void whenDeserializingCombiningAlgorithmThenParsesObjectFormat(String json, CombiningAlgorithm expected)
            throws JacksonException {
        val algorithm = mapper.readValue(json, CombiningAlgorithm.class);
        assertThat(algorithm).isEqualTo(expected);
    }

    static Stream<Arguments> combiningAlgorithmDeserializationCases() {
        return Stream.of(
                arguments("""
                        {"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"ABSTAIN"}""",
                        new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY, ErrorHandling.ABSTAIN)),
                arguments("""
                        {"votingMode":"PRIORITY_PERMIT","defaultDecision":"PERMIT","errorHandling":"ABSTAIN"}""",
                        new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                                ErrorHandling.ABSTAIN)),
                arguments("""
                        {"votingMode":"UNIQUE","defaultDecision":"ABSTAIN","errorHandling":"PROPAGATE"}""",
                        new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE)));
    }

    @Test
    @DisplayName("when deserializing combining algorithm missing field then throws exception")
    void whenDeserializingCombiningAlgorithmMissingFieldThenThrowsException() {
        val json   = """
                {"votingMode":"PRIORITY_DENY"}""";
        val decode = (ThrowingCallable) () -> mapper.readValue(json, CombiningAlgorithm.class);

        assertThatThrownBy(decode).hasMessageContaining(CombiningAlgorithmDeserializer.ERROR_DEFAULT_DECISION_REQUIRED);
    }

    @Test
    @DisplayName("when deserializing combining algorithm with first voting mode then throws exception")
    void whenDeserializingCombiningAlgorithmWithFirstVotingModeThenThrowsException() {
        val json   = """
                {"votingMode":"FIRST","defaultDecision":"DENY","errorHandling":"ABSTAIN"}""";
        val decode = (ThrowingCallable) () -> mapper.readValue(json, CombiningAlgorithm.class);

        assertThatThrownBy(decode).hasMessageContaining(CombiningAlgorithmDeserializer.ERROR_FIRST_NOT_ALLOWED);
    }

    @Test
    @DisplayName("when deserializing combining algorithm with unknown nested object field then valid configuration is accepted")
    void whenDeserializingCombiningAlgorithmWithUnknownNestedObjectFieldThenValidConfigurationIsAccepted()
            throws JacksonException {
        val json      = """
                {"comment":{"author":"Wilbur","note":"keep"},"votingMode":"PRIORITY_DENY","defaultDecision":"DENY","errorHandling":"ABSTAIN"}""";
        val algorithm = mapper.readValue(json, CombiningAlgorithm.class);
        assertThat(algorithm).isEqualTo(
                new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY, ErrorHandling.ABSTAIN));
    }

    @Test
    @DisplayName("when deserializing combining algorithm with unknown nested array field then valid configuration is accepted")
    void whenDeserializingCombiningAlgorithmWithUnknownNestedArrayFieldThenValidConfigurationIsAccepted()
            throws JacksonException {
        val json      = """
                {"tags":["legacy","ignored"],"votingMode":"UNIQUE","defaultDecision":"ABSTAIN","errorHandling":"PROPAGATE"}""";
        val algorithm = mapper.readValue(json, CombiningAlgorithm.class);
        assertThat(algorithm)
                .isEqualTo(new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE));
    }

    @Test
    @DisplayName("when deserializing combining algorithm with unknown field before required fields then no null pointer exception leaks")
    void whenDeserializingCombiningAlgorithmWithUnknownFieldBeforeRequiredFieldsThenNoNullPointerExceptionLeaks() {
        val json   = """
                {"extra":["a","b"],"votingMode":"PRIORITY_DENY"}""";
        val decode = (ThrowingCallable) () -> mapper.readValue(json, CombiningAlgorithm.class);

        assertThatThrownBy(decode).isInstanceOf(JacksonException.class)
                .hasMessageContaining(CombiningAlgorithmDeserializer.ERROR_DEFAULT_DECISION_REQUIRED);
    }

    @Test
    @DisplayName("when serializing pdp configuration then all fields serialized")
    void whenSerializingPDPConfigurationThenAllFieldsSerialized() throws JacksonException {
        val algorithm     = new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY,
                ErrorHandling.ABSTAIN);
        val configuration = new PDPConfiguration("arkham-pdp", "v1.0", algorithm,
                List.of("policy access-control permit", "policy audit-log deny"),
                new PdpData(
                        Value.ofObject(
                                Map.of("serverUrl", Value.of("https://miskatonic.edu"), "maxRetries", Value.of(3))),
                        Value.EMPTY_OBJECT));
        val json          = mapper.writeValueAsString(configuration);

        assertThat(json).contains("\"pdpId\":\"arkham-pdp\"").contains("\"configurationId\":\"v1.0\"")
                .contains("\"combiningAlgorithm\":{\"votingMode\":\"PRIORITY_DENY\"")
                .contains("\"saplDocuments\":[\"policy access-control permit\",\"policy audit-log deny\"]")
                .contains("\"variables\"").contains("\"serverUrl\":\"https://miskatonic.edu\"")
                .contains("\"maxRetries\":3").contains("\"secrets\"");
    }

    @Test
    @DisplayName("when deserializing pdp configuration then all fields restored")
    void whenDeserializingPDPConfigurationThenAllFieldsRestored() throws JacksonException {
        val json          = """
                {
                    "pdpId": "innsmouth-pdp",
                    "configurationId": "ritual-security",
                    "combiningAlgorithm": {"votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN"},
                    "saplDocuments": ["policy deep-ones permit"],
                    "variables": {"depth": 100, "location": "reef"}
                }""";
        val configuration = mapper.readValue(json, PDPConfiguration.class);
        val expected      = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT, DefaultDecision.PERMIT,
                ErrorHandling.ABSTAIN);

        assertThat(configuration).satisfies(c -> {
            assertThat(c.pdpId()).isEqualTo("innsmouth-pdp");
            assertThat(c.configurationId()).isEqualTo("ritual-security");
            assertThat(c.combiningAlgorithm()).isEqualTo(expected);
            assertThat(c.saplDocuments()).containsExactly("policy deep-ones permit");
            assertThat(c.data().variables()).containsEntry("depth", Value.of(100)).containsEntry("location",
                    Value.of("reef"));
        });
    }

    @Test
    @DisplayName("when round tripping pdp configuration then configuration preserved")
    void whenRoundTrippingPDPConfigurationThenConfigurationPreserved() throws JacksonException {
        val algorithm = new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE);
        val original  = new PDPConfiguration("dunwich-pdp", "elder-security", algorithm,
                List.of("policy whateley-access permit action == \"read\"",
                        "policy stone-circles deny subject.sanity < 50"),
                new PdpData(Value.ofObject(Map.of("threshold", Value.of(42), "location", Value.of("standing stones"),
                        "active", Value.TRUE)), Value.EMPTY_OBJECT));

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, PDPConfiguration.class);

        assertThat(restored).isEqualTo(original);
    }

    @Test
    @DisplayName("when round tripping pdp configuration with extensions then extension data preserved")
    void whenRoundTrippingPDPConfigurationWithExtensionsThenExtensionDataPreserved() throws JacksonException {
        val algorithm = new CombiningAlgorithm(VotingMode.UNIQUE, DefaultDecision.ABSTAIN, ErrorHandling.PROPAGATE);
        val original  = new PDPConfiguration("arkham-pdp", "v2", algorithm, Value.EMPTY_OBJECT,
                List.of("policy gate permit"), new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT),
                Map.of("upstreams", Value.ofObject(Map.of("servers", Value.of("mcp-billing")))),
                Map.of("upstreams", Value.ofObject(Map.of("apiKey", Value.of("ENC[ciphertext]")))),
                Set.of("upstreams"));

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, PDPConfiguration.class);

        assertThat(restored).satisfies(actual -> {
            assertThat(actual).isEqualTo(original);
            assertThat(actual.requiredExtensions()).containsExactly("upstreams");
        });
    }

    @MethodSource("invalidPDPConfigurationCases")
    @ParameterizedTest(name = "expected message contains {1}")
    @DisplayName("when deserializing invalid pdp configuration then throws exception")
    void whenDeserializingInvalidPDPConfigurationThenThrowsException(String json, String expectedMessage) {
        val decode = (ThrowingCallable) () -> mapper.readValue(json, PDPConfiguration.class);

        assertThatThrownBy(decode).hasMessageContaining(expectedMessage);
    }

    static Stream<Arguments> invalidPDPConfigurationCases() {
        return Stream.of(
                arguments(
                        """
                                {
                                    "pdpId": "test-pdp",
                                    "configurationId": "test-security",
                                    "combiningAlgorithm": {"votingMode": "FIRST", "defaultDecision": "ABSTAIN", "errorHandling": "ABSTAIN"},
                                    "saplDocuments": [],
                                    "variables": {}
                                }""",
                        CombiningAlgorithmDeserializer.ERROR_FIRST_NOT_ALLOWED),
                arguments(
                        """
                                {
                                    "configurationId": "test-security",
                                    "combiningAlgorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN"},
                                    "saplDocuments": [],
                                    "variables": {}
                                }""",
                        PDPConfigurationDeserializer.ERROR_PDP_ID_REQUIRED),
                arguments(
                        """
                                {
                                    "pdpId": "test-pdp",
                                    "combiningAlgorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN"},
                                    "saplDocuments": [],
                                    "variables": {}
                                }""",
                        PDPConfigurationDeserializer.ERROR_CONFIGURATION_ID_REQUIRED),
                arguments("""
                        {
                            "pdpId": "test-pdp",
                            "configurationId": "test-security",
                            "saplDocuments": [],
                            "variables": {}
                        }""", PDPConfigurationDeserializer.ERROR_COMBINING_ALGORITHM_REQUIRED));
    }

    @Test
    @DisplayName("when deserializing pdp configuration with complex variables then variables preserved")
    void whenDeserializingPDPConfigurationWithComplexVariablesThenVariablesPreserved() throws JacksonException {
        val json          = """
                {
                    "pdpId": "complex-pdp",
                    "configurationId": "complex-security",
                    "combiningAlgorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "PERMIT", "errorHandling": "ABSTAIN"},
                    "saplDocuments": [],
                    "variables": {
                        "nested": {"inner": "value", "count": 5},
                        "array": [1, 2, 3],
                        "bool": true,
                        "nullable": null
                    }
                }""";
        val configuration = mapper.readValue(json, PDPConfiguration.class);

        assertThat(configuration).satisfies(actual -> {
            assertThat(actual.data().variables()).hasSize(4);
            assertThat(actual.data().variables().get("nested")).isInstanceOf(ObjectValue.class);
            assertThat(actual.data().variables().get("array")).isInstanceOf(ArrayValue.class);
            assertThat(actual.data().variables().get("bool")).isEqualTo(Value.TRUE);
            assertThat(actual.data().variables().get("nullable")).isEqualTo(Value.NULL);
        });
    }

    @Test
    @DisplayName("when deserializing pdp configuration with empty documents and variables then defaults to empty collections")
    void whenDeserializingPDPConfigurationWithEmptyDocumentsAndVariablesThenDefaultsToEmptyCollections()
            throws JacksonException {
        val json          = """
                {
                    "pdpId": "empty-pdp",
                    "configurationId": "empty-security",
                    "combiningAlgorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN"}
                }""";
        val configuration = mapper.readValue(json, PDPConfiguration.class);

        assertThat(configuration).satisfies(actual -> {
            assertThat(actual.saplDocuments()).isEmpty();
            assertThat(actual.data().variables()).isEmpty();
        });
    }

    @MethodSource("nonStringSaplDocumentElementCases")
    @ParameterizedTest(name = "saplDocuments element {0}")
    @DisplayName("when deserializing pdp configuration with non string sapl document then throws exception")
    void whenDeserializingPDPConfigurationWithNonStringSaplDocumentThenThrowsException(String element) {
        val document = (ObjectNode) mapper.readTree(
                """
                        {
                            "pdpId": "test-pdp",
                            "configurationId": "test-security",
                            "combiningAlgorithm": {"votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "ABSTAIN"},
                            "variables": {}
                        }""");
        document.putArray("saplDocuments").add("policy valid permit").add(mapper.readTree(element));
        val json   = document.toString();
        val decode = (ThrowingCallable) () -> mapper.readValue(json, PDPConfiguration.class);

        assertThatThrownBy(decode).isInstanceOf(JacksonException.class).hasMessageContaining(
                PDPConfigurationDeserializer.ERROR_EXPECTED_STRING_ELEMENT.formatted("saplDocuments"));
    }

    static Stream<Arguments> nonStringSaplDocumentElementCases() {
        return Stream.of(arguments("42"), arguments("true"), arguments("null"), arguments("{\"policy\":\"bad\"}"),
                arguments("[\"nested\"]"));
    }

    @Test
    @DisplayName("when round tripping pdp configuration with multiline documents then newlines preserved")
    void whenRoundTrippingPDPConfigurationWithMultilineDocumentsThenNewlinesPreserved() throws JacksonException {
        val multilinePolicy = """
                policy "elder-sign-access"
                permit
                    subject.role == "investigator";
                    action == "read";
                    resource.classification != "restricted";
                """;
        val algorithm       = new CombiningAlgorithm(VotingMode.PRIORITY_DENY, DefaultDecision.DENY,
                ErrorHandling.ABSTAIN);
        val original        = new PDPConfiguration("arkham-pdp", "v1.0", algorithm, List.of(multilinePolicy),
                new PdpData(Value.EMPTY_OBJECT, Value.EMPTY_OBJECT));

        val json     = mapper.writeValueAsString(original);
        val restored = mapper.readValue(json, PDPConfiguration.class);

        assertThat(restored).satisfies(actual -> {
            assertThat(actual.saplDocuments()).hasSize(1);
            assertThat(actual.saplDocuments().getFirst()).isEqualTo(multilinePolicy);
            assertThat(actual.saplDocuments().getFirst()).contains("\n");
        });
    }

    @Nested
    @DisplayName("date and time serialization")
    class DateTimeSerializationTests {

        @Test
        @DisplayName("when serializing instant then produces iso8601 string")
        void whenSerializingInstantThenProducesIso8601String() throws JacksonException {
            val instant = Instant.parse("2025-01-06T10:30:00Z");
            val json    = mapper.writeValueAsString(instant);
            assertThat(json).isEqualTo("\"2025-01-06T10:30:00Z\"");
        }

        @Test
        @DisplayName("when deserializing instant then parses iso8601 string")
        void whenDeserializingInstantThenParsesIso8601String() throws JacksonException {
            val json    = "\"2025-01-06T10:30:00Z\"";
            val instant = mapper.readValue(json, Instant.class);
            assertThat(instant).isEqualTo(Instant.parse("2025-01-06T10:30:00Z"));
        }

        @Test
        @DisplayName("when round tripping instant then value preserved")
        void whenRoundTrippingInstantThenValuePreserved() throws JacksonException {
            val original = Instant.parse("2025-01-06T10:30:00.123456789Z");
            val json     = mapper.writeValueAsString(original);
            val restored = mapper.readValue(json, Instant.class);
            assertThat(restored).isEqualTo(original);
        }

        @Test
        @DisplayName("when serializing local date time then produces iso8601 string")
        void whenSerializingLocalDateTimeThenProducesIso8601String() throws JacksonException {
            val dateTime = LocalDateTime.of(2025, Month.JANUARY, 6, 10, 30, 0);
            val json     = mapper.writeValueAsString(dateTime);
            assertThat(json).isEqualTo("\"2025-01-06T10:30:00\"");
        }

        @Test
        @DisplayName("when round tripping local date time then value preserved")
        void whenRoundTrippingLocalDateTimeThenValuePreserved() throws JacksonException {
            val original = LocalDateTime.of(2025, Month.JANUARY, 6, 10, 30, 45, 123456789);
            val json     = mapper.writeValueAsString(original);
            val restored = mapper.readValue(json, LocalDateTime.class);
            assertThat(restored).isEqualTo(original);
        }

        @Test
        @DisplayName("when serializing zoned date time then includes offset")
        void whenSerializingZonedDateTimeThenIncludesOffset() throws JacksonException {
            val dateTime = ZonedDateTime.of(2025, 1, 6, 10, 30, 0, 0, ZoneId.of("Europe/Berlin"));
            val json     = mapper.writeValueAsString(dateTime);
            assertThat(json).contains("2025-01-06T10:30:00").contains("+01:00");
        }

        @Test
        @DisplayName("when round tripping zoned date time then instant preserved")
        void whenRoundTrippingZonedDateTimeThenInstantPreserved() throws JacksonException {
            val original = ZonedDateTime.of(2025, 1, 6, 10, 30, 0, 0, ZoneId.of("America/New_York"));
            val json     = mapper.writeValueAsString(original);
            val restored = mapper.readValue(json, ZonedDateTime.class);
            assertThat(restored.toInstant()).isEqualTo(original.toInstant());
        }
    }
}
