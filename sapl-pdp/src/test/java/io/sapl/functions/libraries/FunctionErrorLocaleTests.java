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

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.parallel.Isolated;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.functions.MethodSignatureProcessor;
import lombok.val;

@Isolated
@ResourceLock(Resources.LOCALE)
@DisplayName("Function errors under a locale with non-ASCII digits")
class FunctionErrorLocaleTests {

    private Locale previous;

    @BeforeEach
    void useArabicIndicDigits() {
        previous = Locale.getDefault();
        Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
    }

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(previous);
    }

    public static class SampleLibrary {
        @Function
        public static Value fixed(TextValue text) {
            return text;
        }

        @Function
        public static Value variable(TextValue first, TextValue... more) {
            return first;
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource
    @DisplayName("Numbers in function errors are written in ASCII digits")
    void whenFunctionReportsNumberThenDigitsAreAscii(String problem, Supplier<Value> call) {
        val reported = call.get().toString();

        assertThat(reported).as(problem).containsPattern("[0-9]").doesNotContainPattern("[\\u0660-\\u0669]");
    }

    static Stream<Arguments> whenFunctionReportsNumberThenDigitsAreAscii() {
        return Stream.of(error("base64Encode input", () -> EncodingFunctionLibrary.base64Encode(encodingInput())),
                error("base64UrlEncode input", () -> EncodingFunctionLibrary.base64UrlEncode(encodingInput())),
                error("base64Decode input", () -> EncodingFunctionLibrary.base64Decode(encodingInput())),
                error("hexEncode input", () -> EncodingFunctionLibrary.hexEncode(encodingInput())),
                error("hexDecode input", () -> EncodingFunctionLibrary.hexDecode(encodingInput())),
                error("digest input",
                        () -> DigestFunctionLibrary.sha256(textOfLength(DigestFunctionLibrary.MAX_INPUT_LENGTH + 1))),
                error("MAC input",
                        () -> MacFunctionLibrary.hmacSha256(textOfLength(MacFunctionLibrary.MAX_INPUT_LENGTH + 1),
                                Value.of("key"))),
                error("CIDR expansion", () -> CidrFunctionLibrary.expand(Value.of("10.0.0.0/8"))),
                error("CIDR address array", () -> CidrFunctionLibrary.merge(addresses(1001))),
                error("transitive closure", () -> GraphFunctionLibrary.transitiveClosure(chain(2000))),
                error("GraphQL query", () -> GraphQLFunctionLibrary.analyzeQuery(textOfLength(512 * 1024 + 1))),
                error("GraphQL schema", () -> GraphQLFunctionLibrary.parseSchema(textOfLength(512 * 1024 + 1))),
                error("glob nesting", () -> glob("{".repeat(60) + "a" + "}".repeat(60))),
                error("glob alternative groups", () -> glob("{a,b}".repeat(31))),
                error("unclosed glob alternative group", () -> glob("a{b")),
                error("unclosed glob character class", () -> glob("a[b")),
                error("glob pattern length", () -> glob("a".repeat(1_000_000))),
                error("glob input length",
                        () -> PatternsFunctionLibrary.matchGlobWithoutDelimiters(Value.of("a"),
                                textOfLength(PatternsFunctionLibrary.MAX_INPUT_LENGTH + 1))),
                error("PEM input", () -> new KeysFunctionLibrary().publicKeyFromPem(textOfLength(300_000))),
                error("certificate input", () -> X509FunctionLibrary.parseCertificate(textOfLength(300_000))),
                error("Ed25519 key length", () -> new KeysFunctionLibrary().publicKeyFromJwk(shortEd25519Jwk())),
                error("Ed25519 X.509 size", () -> new KeysFunctionLibrary().jwkFromPublicKey(ed448Pem())),
                error("exact argument count", () -> callSample("fixed")),
                error("minimum argument count", () -> callSample("variable")),
                error("argument type", () -> callSample("fixed", Value.TRUE)),
                error("variable argument type", () -> callSample("variable", Value.of("a"), Value.TRUE)));
    }

    private static Arguments error(String problem, Supplier<Value> call) {
        return arguments(problem, call);
    }

    private static TextValue encodingInput() {
        return textOfLength(EncodingFunctionLibrary.MAX_INPUT_LENGTH + 1);
    }

    private static TextValue textOfLength(int length) {
        return Value.of("a".repeat(length));
    }

    private static Value glob(String pattern) {
        return PatternsFunctionLibrary.matchGlobWithoutDelimiters(Value.of(pattern), Value.of("a"));
    }

    private static ArrayValue addresses(int count) {
        val builder = ArrayValue.builder();
        for (var i = 0; i < count; i++) {
            builder.add(Value.of("192.168.1.0/24"));
        }
        return builder.build();
    }

    private static ObjectValue chain(int length) {
        val builder = ObjectValue.builder();
        for (var i = 0; i < length; i++) {
            builder.put("n" + i, ArrayValue.builder().add(Value.of("n" + (i + 1))).build());
        }
        return builder.build();
    }

    private static ObjectValue shortEd25519Jwk() {
        return ObjectValue.builder().put("kty", Value.of("OKP")).put("crv", Value.of("Ed25519"))
                .put("x", Value.of("AAAA")).build();
    }

    private static TextValue ed448Pem() {
        try {
            val encoded = KeyPairGenerator.getInstance("Ed448").generateKeyPair().getPublic().getEncoded();
            return Value.of("-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(encoded)
                    + "\n-----END PUBLIC KEY-----");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Value callSample(String function, Value... arguments) {
        val method        = Stream.of(SampleLibrary.class.getMethods()).filter(m -> function.equals(m.getName()))
                .findFirst().orElseThrow();
        val specification = MethodSignatureProcessor.functionSpecification(null, "sample", method);
        return specification.function().apply(new FunctionInvocation("sample." + function, List.of(arguments)));
    }
}
