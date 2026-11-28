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
package io.sapl.api.flatbuffers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.util.HexFormat;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.google.flatbuffers.FlatBufferBuilder;

import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.pdp.AuthorizationDecision;
import io.sapl.api.pdp.AuthorizationSubscription;
import io.sapl.api.pdp.Decision;
import io.sapl.api.pdp.IdentifiableAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationDecision;
import io.sapl.api.pdp.MultiAuthorizationSubscription;
import lombok.val;

@DisplayName("SaplFlatBuffersCodec")
class SaplFlatBuffersCodecTests {

    @Nested
    @DisplayName("Value serialization")
    class ValueSerializationTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource("valueTestCases")
        @DisplayName("should round-trip Value types correctly")
        void shouldRoundTripValueTypes(String description, Value original) {
            var bytes        = SaplFlatBuffersCodec.writeValue(original);
            var deserialized = SaplFlatBuffersCodec.readValue(bytes);
            assertThat(deserialized).isEqualTo(original);
        }

        @ParameterizedTest(name = "rejected on decode: {0}")
        @MethodSource
        @DisplayName("a number exceeding the precision or scale bound fails closed to an error on decode")
        void whenDecodedNumberExceedsBoundThenError(String description, NumberValue value) {
            var bytes  = SaplFlatBuffersCodec.writeValue(value);
            var result = SaplFlatBuffersCodec.readValue(bytes);
            assertThat(result).isInstanceOf(ErrorValue.class);
        }

        static Stream<Arguments> whenDecodedNumberExceedsBoundThenError() {
            return Stream.of(arguments("extreme negative scale", new NumberValue(new BigDecimal("1E1000000000"))),
                    arguments("excessive precision", new NumberValue(new BigDecimal("1".repeat(1500)))));
        }

        static Stream<Arguments> valueTestCases() {
            return Stream.of(arguments("null value", Value.NULL), arguments("undefined value", Value.UNDEFINED),
                    arguments("boolean true", Value.of(true)), arguments("boolean false", Value.of(false)),
                    arguments("integer number", new NumberValue(new BigDecimal("42"))),
                    arguments("decimal number", new NumberValue(new BigDecimal("2.5"))),
                    arguments("negative number", new NumberValue(new BigDecimal("-999"))),
                    arguments("large number", new NumberValue(new BigDecimal("12345678901234567890"))),
                    arguments("empty string", Value.of("")), arguments("simple string", Value.of("hello")),
                    arguments("string with unicode", Value.of("hello world")),
                    arguments("empty array", Value.EMPTY_ARRAY),
                    arguments("array with elements",
                            ArrayValue.builder().add(Value.of(1)).add(Value.of("two")).add(Value.of(true)).build()),
                    arguments("nested array",
                            ArrayValue.builder().add(ArrayValue.builder().add(Value.of(1)).build()).build()),
                    arguments("empty object", Value.EMPTY_OBJECT),
                    arguments("simple object", ObjectValue.builder().put("key", Value.of("value")).build()),
                    arguments("nested object",
                            ObjectValue.builder().put("outer", ObjectValue.builder().put("inner", Value.of(42)).build())
                                    .build()),
                    arguments("complex structure",
                            ObjectValue.builder().put("name", Value.of("test"))
                                    .put("values", ArrayValue.builder().add(Value.of(1)).add(Value.of(2)).build())
                                    .put("nested", ObjectValue.builder().put("flag", Value.of(true)).build()).build()),
                    arguments("error value", Value.error("test error message")),
                    arguments("deeply nested mixed types", createDeeplyNestedMixedTypes()),
                    arguments("array of arrays of objects", createArrayOfArraysOfObjects()),
                    arguments("object with all value types", createObjectWithAllValueTypes()));
        }

        private static Value createDeeplyNestedMixedTypes() {
            return ObjectValue.builder()
                    .put("level1",
                            ObjectValue.builder().put("level2", ObjectValue.builder().put("level3", ArrayValue.builder()
                                    .add(ObjectValue.builder()
                                            .put("level4",
                                                    ArrayValue.builder().add(Value.of("deep string"))
                                                            .add(new NumberValue(new BigDecimal("999.999")))
                                                            .add(Value.NULL).add(Value.of(true)).build())
                                            .build())
                                    .add(Value.error("nested error")).build()).build()).build())
                    .build();
        }

        private static Value createArrayOfArraysOfObjects() {
            return ArrayValue.builder()
                    .add(ArrayValue.builder().add(ObjectValue.builder().put("a", Value.of(1)).build())
                            .add(ObjectValue.builder().put("b", Value.of(2)).build()).build())
                    .add(ArrayValue.builder().add(ObjectValue.builder()
                            .put("nested", ArrayValue.builder().add(Value.of("x")).add(Value.of("y")).build()).build())
                            .build())
                    .add(ArrayValue.builder().add(Value.NULL).add(Value.UNDEFINED).add(Value.error("array error"))
                            .build())
                    .build();
        }

        private static Value createObjectWithAllValueTypes() {
            return ObjectValue.builder().put("nullField", Value.NULL).put("undefinedField", Value.UNDEFINED)
                    .put("boolTrue", Value.of(true)).put("boolFalse", Value.of(false))
                    .put("integer", new NumberValue(new BigDecimal("42")))
                    .put("decimal", new NumberValue(new BigDecimal("2.718281828")))
                    .put("negativeNumber", new NumberValue(new BigDecimal("-12345"))).put("emptyString", Value.of(""))
                    .put("textValue", Value.of("hello world")).put("emptyArray", Value.EMPTY_ARRAY)
                    .put("emptyObject", Value.EMPTY_OBJECT).put("errorValue", Value.error("field error"))
                    .put("nestedArray",
                            ArrayValue.builder().add(Value.of(1))
                                    .add(ObjectValue.builder().put("inner", Value.of(true)).build()).build())
                    .put("nestedObject", ObjectValue.builder()
                            .put("deep", ObjectValue.builder().put("deeper", Value.of("bottom")).build()).build())
                    .build();
        }
    }

    @Nested
    @DisplayName("AuthorizationSubscription serialization")
    class AuthorizationSubscriptionSerializationTests {

        static Stream<Arguments> wireForms() {
            val secrets = ObjectValue.builder().put("archiveKey", Value.of("miskatonic-restricted-section-7731"))
                    .build();
            return Stream.of(arguments("without secrets",
                    new AuthorizationSubscription(Value.of("librarian"), Value.of("read"), Value.of("necronomicon"),
                            Value.UNDEFINED, Value.EMPTY_OBJECT),
                    "1400000000000e001800140010000c00080004000e0000001400000028000000380000006400000088000000acffffff08000000000000067effffff0400000000000000c4ffffff0c000000000000070400040004000000d8ffffff0800000000000004aaffffff040000000c0000006e6563726f6e6f6d69636f6e0000000008000c000b000400080000000800000000000004daffffff0400000004000000726561640000000008000a0009000400080000000c00000000040600080004000600000004000000090000006c696272617269616e000000"),
                    arguments("with secrets",
                            new AuthorizationSubscription(Value.of("librarian"), Value.of("read"),
                                    Value.of("necronomicon"), Value.of("night"), secrets),
                            "1400000000000e001800140010000c00080004000e000000140000008c000000a8000000d4000000f80000003cffffff08000000000000060effffff04000000010000000c00000008000c00080004000800000008000000400000006cffffff08000000000000043effffff04000000220000006d69736b61746f6e69632d726573747269637465642d73656374696f6e2d3737333100000a000000617263686976654b65790000b8ffffff08000000000000048affffff04000000050000006e69676874000000d8ffffff0800000000000004aaffffff040000000c0000006e6563726f6e6f6d69636f6e0000000008000c000b000400080000000800000000000004daffffff0400000004000000726561640000000008000a0009000400080000000c00000000040600080004000600000004000000090000006c696272617269616e000000"));
        }

        @ParameterizedTest(name = "{0}")
        @MethodSource("wireForms")
        @DisplayName("writes and reads the established binary wire form")
        void whenEncodedThenBytesAreTheEstablishedWireForm(String description, AuthorizationSubscription subscription,
                String hexBytes) {
            assertThat(HexFormat.of().formatHex(SaplFlatBuffersCodec.writeAuthorizationSubscription(subscription)))
                    .isEqualTo(hexBytes);
            assertThat(SaplFlatBuffersCodec.readAuthorizationSubscription(HexFormat.of().parseHex(hexBytes)))
                    .isEqualTo(subscription);
        }

        @Test
        @DisplayName("should round-trip subscription with all fields")
        void shouldRoundTripSubscriptionWithAllFields() {
            var subscription = new AuthorizationSubscription(Value.of("user123"), Value.of("read"),
                    Value.of("document/456"), ObjectValue.builder().put("time", Value.of("morning")).build(),
                    ObjectValue.builder().put("apiKey", Value.of("secret123")).build());

            var bytes        = SaplFlatBuffersCodec.writeAuthorizationSubscription(subscription);
            var deserialized = SaplFlatBuffersCodec.readAuthorizationSubscription(bytes);

            assertThat(deserialized).satisfies(s -> {
                assertThat(s.subject()).isEqualTo(subscription.subject());
                assertThat(s.action()).isEqualTo(subscription.action());
                assertThat(s.resource()).isEqualTo(subscription.resource());
                assertThat(s.environment()).isEqualTo(subscription.environment());
                assertThat(s.secrets()).isEqualTo(subscription.secrets());
            });
        }

        @Test
        @DisplayName("should round-trip subscription with undefined fields")
        void shouldRoundTripSubscriptionWithUndefinedFields() {
            var subscription = new AuthorizationSubscription(Value.of("user"), Value.of("action"), Value.UNDEFINED,
                    Value.UNDEFINED, Value.EMPTY_OBJECT);

            var bytes        = SaplFlatBuffersCodec.writeAuthorizationSubscription(subscription);
            var deserialized = SaplFlatBuffersCodec.readAuthorizationSubscription(bytes);

            assertThat(deserialized).satisfies(d -> {
                assertThat(d.resource()).isEqualTo(Value.UNDEFINED);
                assertThat(d.environment()).isEqualTo(Value.UNDEFINED);
                assertThat(d.secrets().expose()).isEqualTo(Value.EMPTY_OBJECT);
            });
        }
    }

    @Nested
    @DisplayName("AuthorizationDecision serialization")
    class AuthorizationDecisionSerializationTests {

        @ParameterizedTest(name = "{0}")
        @MethodSource("decisionTestCases")
        @DisplayName("should round-trip decisions correctly")
        void shouldRoundTripDecisions(String description, Decision decision) {
            var authDecision = new AuthorizationDecision(decision, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY,
                    Value.UNDEFINED);

            var bytes        = SaplFlatBuffersCodec.writeAuthorizationDecision(authDecision);
            var deserialized = SaplFlatBuffersCodec.readAuthorizationDecision(bytes);

            assertThat(deserialized.decision()).isEqualTo(decision);
        }

        static Stream<Arguments> decisionTestCases() {
            return Stream.of(arguments("PERMIT", Decision.PERMIT), arguments("DENY", Decision.DENY),
                    arguments("SUSPEND", Decision.SUSPEND), arguments("INDETERMINATE", Decision.INDETERMINATE),
                    arguments("NOT_APPLICABLE", Decision.NOT_APPLICABLE));
        }

        @Test
        @DisplayName("should round-trip decision with obligations and advice")
        void shouldRoundTripDecisionWithObligationsAndAdvice() {
            var obligations = ArrayValue.builder().add(ObjectValue.builder().put("type", Value.of("log")).build())
                    .build();
            var advice      = ArrayValue.builder().add(ObjectValue.builder().put("type", Value.of("notify")).build())
                    .build();
            var resource    = ObjectValue.builder().put("filtered", Value.of(true)).build();

            var authDecision = new AuthorizationDecision(Decision.PERMIT, obligations, advice, resource);

            var bytes        = SaplFlatBuffersCodec.writeAuthorizationDecision(authDecision);
            var deserialized = SaplFlatBuffersCodec.readAuthorizationDecision(bytes);

            assertThat(deserialized).satisfies(d -> {
                assertThat(d.decision()).isEqualTo(Decision.PERMIT);
                assertThat(d.obligations()).isEqualTo(obligations);
                assertThat(d.advice()).isEqualTo(advice);
                assertThat(d.resource()).isEqualTo(resource);
            });
        }
    }

    @Nested
    @DisplayName("MultiAuthorizationSubscription serialization")
    class MultiAuthorizationSubscriptionSerializationTests {

        @Test
        @DisplayName("should round-trip empty multi-subscription")
        void shouldRoundTripEmptyMultiSubscription() {
            var multi = new MultiAuthorizationSubscription();

            var bytes        = SaplFlatBuffersCodec.writeMultiAuthorizationSubscription(multi);
            var deserialized = SaplFlatBuffersCodec.readMultiAuthorizationSubscription(bytes);

            assertThat(deserialized.hasSubscriptions()).isFalse();
        }

        @Test
        @DisplayName("should round-trip multi-subscription with multiple entries")
        void shouldRoundTripMultiSubscriptionWithMultipleEntries() {
            var multi = new MultiAuthorizationSubscription();
            multi.addSubscription("sub1", new AuthorizationSubscription(Value.of("user1"), Value.of("read"),
                    Value.of("doc1"), Value.UNDEFINED, Value.EMPTY_OBJECT));
            multi.addSubscription("sub2", new AuthorizationSubscription(Value.of("user2"), Value.of("write"),
                    Value.of("doc2"), Value.UNDEFINED, Value.EMPTY_OBJECT));

            var bytes        = SaplFlatBuffersCodec.writeMultiAuthorizationSubscription(multi);
            var deserialized = SaplFlatBuffersCodec.readMultiAuthorizationSubscription(bytes);

            assertThat(deserialized).isInstanceOfSatisfying(MultiAuthorizationSubscription.class, d -> {
                assertThat(d.size()).isEqualTo(2);
                assertThat(d.getSubscription("sub1").subject()).isEqualTo(Value.of("user1"));
                assertThat(d.getSubscription("sub2").action()).isEqualTo(Value.of("write"));
            });
        }
    }

    @Nested
    @DisplayName("MultiAuthorizationDecision serialization")
    class MultiAuthorizationDecisionSerializationTests {

        @Test
        @DisplayName("should round-trip empty multi-decision")
        void shouldRoundTripEmptyMultiDecision() {
            var multi = new MultiAuthorizationDecision();

            var bytes        = SaplFlatBuffersCodec.writeMultiAuthorizationDecision(multi);
            var deserialized = SaplFlatBuffersCodec.readMultiAuthorizationDecision(bytes);

            assertThat(deserialized.size()).isZero();
        }

        @Test
        @DisplayName("should round-trip multi-decision with multiple entries")
        void shouldRoundTripMultiDecisionWithMultipleEntries() {
            var multi = new MultiAuthorizationDecision();
            multi.setDecision("sub1",
                    new AuthorizationDecision(Decision.PERMIT, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED));
            multi.setDecision("sub2",
                    new AuthorizationDecision(Decision.DENY, Value.EMPTY_ARRAY, Value.EMPTY_ARRAY, Value.UNDEFINED));

            var bytes        = SaplFlatBuffersCodec.writeMultiAuthorizationDecision(multi);
            var deserialized = SaplFlatBuffersCodec.readMultiAuthorizationDecision(bytes);

            assertThat(deserialized).isInstanceOfSatisfying(MultiAuthorizationDecision.class, d -> {
                assertThat(d.size()).isEqualTo(2);
                assertThat(d.getDecision("sub1").decision()).isEqualTo(Decision.PERMIT);
                assertThat(d.getDecision("sub2").decision()).isEqualTo(Decision.DENY);
            });
        }
    }

    @Nested
    @DisplayName("IdentifiableAuthorizationDecision serialization")
    class IdentifiableAuthorizationDecisionSerializationTests {

        @Test
        @DisplayName("should round-trip identifiable decision")
        void shouldRoundTripIdentifiableDecision() {
            var idDec = new IdentifiableAuthorizationDecision("subscription-123",
                    new AuthorizationDecision(Decision.PERMIT,
                            ArrayValue.builder().add(ObjectValue.builder().put("log", Value.of(true)).build()).build(),
                            Value.EMPTY_ARRAY, Value.UNDEFINED));

            var bytes        = SaplFlatBuffersCodec.writeIdentifiableAuthorizationDecision(idDec);
            var deserialized = SaplFlatBuffersCodec.readIdentifiableAuthorizationDecision(bytes);

            assertThat(deserialized).satisfies(d -> {
                assertThat(d.subscriptionId()).isEqualTo("subscription-123");
                assertThat(d.decision().decision()).isEqualTo(Decision.PERMIT);
                assertThat(d.decision().obligations()).hasSize(1);
            });
        }
    }

    @Nested
    @DisplayName("malformed buffer handling")
    class MalformedBufferTests {

        @ParameterizedTest(name = "{0} without its payload is rejected")
        @MethodSource("missingPayloadKinds")
        @DisplayName("a value requiring a union payload rejects a missing payload explicitly")
        void whenUnionPayloadMissingThenRejectedExplicitly(String description, byte kindType) {
            val malformed = valueWithoutPayload(kindType);

            assertThatThrownBy(() -> SaplFlatBuffersCodec.readValue(malformed))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage(SaplFlatBuffersCodec.ERROR_MALFORMED_BUFFER)
                    .hasRootCauseInstanceOf(IllegalArgumentException.class);
        }

        static Stream<Arguments> missingPayloadKinds() {
            return Stream.of(arguments("boolean", (byte) 2), arguments("number", (byte) 3), arguments("text", (byte) 4),
                    arguments("array", (byte) 5), arguments("object", (byte) 6), arguments("error", (byte) 8));
        }

        @Test
        @DisplayName("a null value needs no union payload")
        void whenNullHasNoPayloadThenDecodedAsNull() {
            val encoded = valueWithoutPayload((byte) 1);

            assertThat(SaplFlatBuffersCodec.readValue(encoded)).isEqualTo(Value.NULL);
        }

        @ParameterizedTest(name = "kind {0} without a payload decodes as undefined")
        @ValueSource(bytes = { 0, 7 })
        @DisplayName("absent and undefined values need no union payload")
        void whenUndefinedHasNoPayloadThenDecodedAsUndefined(byte kindType) {
            val encoded = valueWithoutPayload(kindType);

            assertThat(SaplFlatBuffersCodec.readValue(encoded)).isEqualTo(Value.UNDEFINED);
        }

        private static byte[] valueWithoutPayload(byte kindType) {
            val builder = new FlatBufferBuilder();
            FbValue.startFbValue(builder);
            FbValue.addKindType(builder, kindType);
            builder.finish(FbValue.endFbValue(builder));
            return builder.sizedByteArray();
        }

        static Stream<Arguments> decoders() {
            return Stream.of(arguments("readValue", (Consumer<byte[]>) SaplFlatBuffersCodec::readValue),
                    arguments("readAuthorizationSubscription",
                            (Consumer<byte[]>) SaplFlatBuffersCodec::readAuthorizationSubscription),
                    arguments("readAuthorizationDecision",
                            (Consumer<byte[]>) SaplFlatBuffersCodec::readAuthorizationDecision),
                    arguments("readMultiAuthorizationSubscription",
                            (Consumer<byte[]>) SaplFlatBuffersCodec::readMultiAuthorizationSubscription),
                    arguments("readMultiAuthorizationDecision",
                            (Consumer<byte[]>) SaplFlatBuffersCodec::readMultiAuthorizationDecision),
                    arguments("readIdentifiableAuthorizationDecision",
                            (Consumer<byte[]>) SaplFlatBuffersCodec::readIdentifiableAuthorizationDecision));
        }

        @ParameterizedTest(name = "{0} rejects a truncated buffer")
        @MethodSource("decoders")
        @DisplayName("a malformed buffer fails closed with a controlled exception, not a leaked decode error")
        void whenBufferTruncatedThenFailsClosed(String name, Consumer<byte[]> decoder) {
            var malformed = new byte[] { 1, 2, 3 };

            assertThatThrownBy(() -> decoder.accept(malformed)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
