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
package io.sapl.attributes.libraries;

import com.github.valfirst.slf4jtest.LoggingEvent;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jwt.JWTClaimsSet;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.model.Value;
import io.sapl.api.test.stream.MutableClock;
import io.sapl.api.test.stream.StreamAssertions;
import io.sapl.api.test.stream.TestTimeScheduler;
import io.sapl.attributes.libraries.util.Base64DataUtil;
import io.sapl.attributes.libraries.util.JWTTestUtility;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.github.valfirst.slf4jtest.LoggingEvent.warn;
import static com.github.valfirst.slf4jtest.TestLoggerFactory.getTestLogger;
import static io.sapl.api.model.ValueJsonMarshaller.json;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.NOW;
import static io.sapl.attributes.libraries.JWTAttributeTestSupport.toldOf;
import static io.sapl.attributes.libraries.JWTKeyProvider.MAX_KEY_RESPONSE_BYTES;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_HTTP;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_INSECURE_ALLOWED;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_INSECURE_SCHEME;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_IO;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_OVERSIZE;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_UNDECODABLE;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_URL_NOT_TEXT;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KEY_SERVER_URL_UNUSABLE;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KID_DOT_SEGMENT;
import static io.sapl.attributes.libraries.JWTKeyProvider.WARN_JWT_KID_REJECTED;
import static io.sapl.attributes.libraries.JWTPolicyInformationPoint.ERROR_JWT_CONFIG_MISSING;
import static io.sapl.attributes.libraries.JWTPolicyInformationPoint.ERROR_KEY_PROVIDER_CONFIG_FAIL;
import static io.sapl.attributes.libraries.JWTPolicyInformationPointTests.ctx;
import static io.sapl.attributes.libraries.util.JWTTestUtility.es256TokenOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
@DisplayName("JWT key server that gives no key")
class JWTKeyServerFailureTests {

    private static final JsonMapper  MAPPER           = JsonMapper.builder().build();
    private static final String      KEY_ID           = "key-1";
    private static final IOException CONNECTION_RESET = new IOException("Connection reset");

    // The URL carries credentials, which a message that repeated it would show.
    private static final String HOST_AND_PATH      = "operator:hunter2@keys.example/public-keys/{kid}?access=hunter2";
    private static final String OVER_HTTPS         = """
            {"url":"https://%s"}""".formatted(HOST_AND_PATH);
    private static final String OVER_HTTP          = """
            {"url":"http://%s"}""".formatted(HOST_AND_PATH);
    private static final String OVER_HTTP_OPTED_IN = """
            {"url":"http://%s","allowInsecureTransport":true}""".formatted(HOST_AND_PATH);

    /** What the key server does with a request. */
    enum Answer {
        NOT_FOUND,
        BODY_OVER_THE_LIMIT,
        BODY_THAT_IS_NO_KEY,
        CONNECTION_FAILS
    }

    @Mock
    private HttpClient httpClient;

    @Mock
    private HttpResponse<InputStream> response;

    @AfterEach
    @BeforeEach
    void clearLog() {
        getTestLogger(JWTKeyProvider.class).clear();
        getTestLogger(JWTPolicyInformationPoint.class).clearAll();
    }

    private void keyServerAnswersWith(Answer answer) throws IOException, InterruptedException {
        switch (answer) {
        case NOT_FOUND           -> answerOf(404, new byte[0]);
        case BODY_OVER_THE_LIMIT -> answerOf(200, new byte[MAX_KEY_RESPONSE_BYTES + 1]);
        case BODY_THAT_IS_NO_KEY -> answerOf(200, "no key".getBytes(StandardCharsets.UTF_8));
        case CONNECTION_FAILS    ->
            lenient().doThrow(CONNECTION_RESET).when(httpClient).send(any(HttpRequest.class), any());
        }
    }

    private void answerOf(int status, byte[] body) throws IOException, InterruptedException {
        lenient().when(response.statusCode()).thenReturn(status);
        lenient().when(response.body()).thenReturn(new ByteArrayInputStream(body));
        lenient().doReturn(response).when(httpClient).send(any(HttpRequest.class), any());
    }

    private static String keyServerAt(String urlAsJson) {
        return """
                {"url":%s,"allowInsecureTransport":true}""".formatted(urlAsJson);
    }

    static List<Arguments> refusals() {
        return List.of(
                arguments("a key id with a character that is not permitted", "a b", OVER_HTTPS, Answer.NOT_FOUND,
                        List.of(warn(WARN_JWT_KID_REJECTED))),
                arguments("the key id ..", "..", OVER_HTTPS, Answer.NOT_FOUND, List.of(warn(WARN_JWT_KID_DOT_SEGMENT))),
                arguments("http without the opt-in", KEY_ID, OVER_HTTP, Answer.NOT_FOUND,
                        List.of(warn(WARN_JWT_KEY_SERVER_INSECURE_SCHEME, KEY_ID))),
                arguments("http with the opt-in, key not found", KEY_ID, OVER_HTTP_OPTED_IN, Answer.NOT_FOUND,
                        List.of(warn(WARN_JWT_KEY_SERVER_INSECURE_ALLOWED, KEY_ID),
                                warn(WARN_JWT_KEY_SERVER_HTTP, 404, KEY_ID))),
                arguments("status 404", KEY_ID, OVER_HTTPS, Answer.NOT_FOUND,
                        List.of(warn(WARN_JWT_KEY_SERVER_HTTP, 404, KEY_ID))),
                arguments("a body beyond the limit", KEY_ID, OVER_HTTPS, Answer.BODY_OVER_THE_LIMIT,
                        List.of(warn(WARN_JWT_KEY_SERVER_OVERSIZE, KEY_ID, MAX_KEY_RESPONSE_BYTES))),
                arguments("a body that is no key", KEY_ID, OVER_HTTPS, Answer.BODY_THAT_IS_NO_KEY,
                        List.of(warn(WARN_JWT_KEY_SERVER_UNDECODABLE, KEY_ID))),
                arguments("a connection that fails", KEY_ID, OVER_HTTPS, Answer.CONNECTION_FAILS,
                        List.of(warn(WARN_JWT_KEY_SERVER_IO, KEY_ID, CONNECTION_RESET.toString()))),
                arguments("a URL that is a number", KEY_ID, keyServerAt("5"), Answer.NOT_FOUND,
                        List.of(warn(WARN_JWT_KEY_SERVER_URL_NOT_TEXT))),
                arguments("a URL with a space", KEY_ID,
                        keyServerAt("\"https://operator:hunter2@keys.example/public keys/{kid}\""), Answer.NOT_FOUND,
                        List.of(warn(WARN_JWT_KEY_SERVER_URL_UNUSABLE, KEY_ID))));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("refusals")
    @DisplayName("when no key is given then the log tells the reason with the key id and never the URL of the key server")
    void whenNoKeyIsGivenThenLogTellsReasonWithoutUrl(String description, String keyId, String publicKeyServer,
            Answer answer, List<LoggingEvent> logged) throws Exception {
        keyServerAnswersWith(answer);
        val provider = new JWTKeyProvider(httpClient, new MutableClock(NOW));

        val key = provider.provide(keyId, MAPPER.readTree(publicKeyServer));

        assertThat(key).isEmpty();
        assertThat(getTestLogger(JWTKeyProvider.class).getLoggingEvents()).containsExactlyElementsOf(logged);
    }

    @Test
    @DisplayName("when keys are refused for the same reason in a row then the log tells that reason once and still tells another reason")
    void whenSameReasonRepeatsThenLogTellsItOnceAndStillTellsAnotherReason() throws Exception {
        keyServerAnswersWith(Answer.NOT_FOUND);
        val provider  = new JWTKeyProvider(httpClient, new MutableClock(NOW));
        val keyServer = MAPPER.readTree(OVER_HTTPS);

        provider.provide(KEY_ID, keyServer);
        provider.provide("another-key", keyServer);
        provider.provide("a b", keyServer);

        assertThat(getTestLogger(JWTKeyProvider.class).getLoggingEvents())
                .containsExactly(warn(WARN_JWT_KEY_SERVER_HTTP, 404, KEY_ID), warn(WARN_JWT_KID_REJECTED));
    }

    static List<Arguments> configurationsTheAttributeRejects() {
        val withCachingTimeThatIsNoNumber = Map.of("jwt", json("""
                {"publicKeyServer":{"url":"https://keys.example/{kid}","keyCachingTtlMillis":"soon"}}"""));
        return List.of(arguments("no variable jwt", Map.of(), ERROR_JWT_CONFIG_MISSING), arguments(
                "a caching time that is no number", withCachingTimeThatIsNoNumber, ERROR_KEY_PROVIDER_CONFIG_FAIL));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("configurationsTheAttributeRejects")
    @DisplayName("when token after token meets a configuration the attribute rejects then the log tells it once")
    void whenConfigurationIsRejectedForTokenAfterTokenThenLogTellsItOnce(String description,
            Map<String, Value> variables, String message) {
        val clock   = new MutableClock(NOW);
        val pip     = new JWTPolicyInformationPoint(new JWTKeyProvider(httpClient, clock), clock,
                new TestTimeScheduler(NOW));
        val token   = es256TokenOf("""
                {"alg":"ES256","kid":"key-1"}""", """
                {"sub":"user"}""", Base64DataUtil.generateECKeyPair().getPrivate());
        val context = ctx(variables, Map.of("jwt", Value.of(token)));

        StreamAssertions.assertThat(pip.token(context)).drain();
        StreamAssertions.assertThat(pip.token(context)).drain();

        assertThat(getTestLogger(JWTPolicyInformationPoint.class).getAllLoggingEvents())
                .extracting(LoggingEvent::getMessage).containsExactly(message);
    }

    static List<Arguments> urlsThatCannotBeRequested() {
        return List.of(arguments("a space in the path", "\"https://keys.example/public keys/{kid}\""),
                arguments("the scheme ftp", "\"ftp://keys.example/public-keys/{kid}\""),
                arguments("no scheme", "\"keys.example/public-keys/{kid}\""), arguments("an empty text", "\"\""),
                arguments("https without a host", "\"https:///public-keys/{kid}\""),
                arguments("https and no slashes", "\"https:public-keys/{kid}\""), arguments("an object", "{}"),
                arguments("an array", "[\"https://keys.example/public-keys/{kid}\"]"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("urlsThatCannotBeRequested")
    @DisplayName("when the URL of the key server cannot be requested then the token is untrusted and no key is requested")
    void whenUrlOfKeyServerCannotBeRequestedThenTokenIsUntrusted(String description, String urlAsJson)
            throws JOSEException {
        val values = toldOfTokenWithKeyServer(keyServerAt(urlAsJson), httpClient);

        assertThat(values).singleElement().isInstanceOfSatisfying(ObjectValue.class,
                told -> assertThat(told.get("validity")).isEqualTo(Value.of("UNTRUSTED")));
        verifyNoInteractions(httpClient);
    }

    @Test
    @DisplayName("when the port of the key server is beyond the range of ports then the token is untrusted")
    void whenPortOfKeyServerIsOutOfRangeThenTokenIsUntrusted() throws JOSEException {
        val values = toldOfTokenWithKeyServer(keyServerAt("\"https://localhost:99999/public-keys/{kid}\""),
                HttpClient.newHttpClient());

        assertThat(values).singleElement().isInstanceOfSatisfying(ObjectValue.class,
                told -> assertThat(told.get("validity")).isEqualTo(Value.of("UNTRUSTED")));
    }

    private static List<Value> toldOfTokenWithKeyServer(String publicKeyServer, HttpClient client)
            throws JOSEException {
        val token     = JWTTestUtility.buildAndSignJwt(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(KEY_ID).build(),
                new JWTClaimsSet.Builder().build(), Base64DataUtil.generateECKeyPair());
        val variables = Map.of("jwt", json("""
                {"publicKeyServer":%s}""".formatted(publicKeyServer)));
        return toldOf(token.value(), variables, client);
    }

}
