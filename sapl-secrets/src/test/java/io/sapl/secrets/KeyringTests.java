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
package io.sapl.secrets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.OctetKeyPair;
import com.nimbusds.jose.jwk.gen.OctetKeyPairGenerator;
import com.nimbusds.jose.util.Base64URL;

import lombok.val;

@DisplayName("Keyring (key-id routing)")
class KeyringTests {

    private final OctetKeyPair keyA = SecretSealing.generateRecipientKey("a");

    @Test
    @DisplayName("a key without a key id is rejected, failing closed")
    void whenKeyHasNoKeyIdThenThrows() {
        val nullKidKey = new OctetKeyPair.Builder(keyA).keyID(null).build();
        assertThatThrownBy(() -> Keyring.of(nullKidKey)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_MISSING_KEY_ID);
    }

    @Test
    @DisplayName("two keys sharing a key id are rejected, failing closed")
    void whenTwoKeysShareKeyIdThenThrows() {
        val keyA1 = SecretSealing.generateRecipientKey("a");
        val keyA2 = SecretSealing.generateRecipientKey("a");
        assertThatThrownBy(() -> Keyring.of(keyA1, keyA2)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_DUPLICATE_KEY_ID.formatted("a"));
    }

    @Test
    @DisplayName("the same key material under different key ids is rejected")
    void whenKeyMaterialIsDuplicatedThenThrows() {
        val duplicate = new OctetKeyPair.Builder(keyA).keyID("b").build();

        assertThatThrownBy(() -> Keyring.of(keyA, duplicate)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_DUPLICATE_KEY_MATERIAL);
    }

    @ValueSource(booleans = { false, true })
    @ParameterizedTest(name = "original key present = {0}")
    @DisplayName("a private key with another key's public coordinate is rejected")
    void whenPublicCoordinateDoesNotMatchPrivateKeyThenThrows(boolean includeOriginal) {
        val keyB         = SecretSealing.generateRecipientKey("b");
        val inconsistent = new OctetKeyPair.Builder(keyB).d(keyA.getD()).build();
        val keys         = includeOriginal ? new OctetKeyPair[] { keyA, inconsistent }
                : new OctetKeyPair[] { inconsistent };

        assertThatThrownBy(() -> Keyring.of(keys)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_INCONSISTENT_KEY_PAIR.formatted("b"));
    }

    @Test
    @DisplayName("a truncated private coordinate is rejected")
    void whenPrivateCoordinateIsTruncatedThenThrows() {
        val truncated = new OctetKeyPair.Builder(keyA).d(Base64URL.encode(new byte[31])).build();

        assertThatThrownBy(() -> Keyring.of(truncated)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_CANNOT_DERIVE_PUBLIC_KEY.formatted("a"));
    }

    @Test
    @DisplayName("a public-only recipient key is rejected")
    void whenKeyIsPublicThenThrows() {
        val publicKey = keyA.toPublicJWK();

        assertThatThrownBy(() -> Keyring.of(publicKey)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_KEY_MUST_BE_PRIVATE);
    }

    @Test
    @DisplayName("a private key on another curve is rejected")
    void whenKeyUsesAnotherCurveThenThrows() throws Exception {
        val ed25519 = new OctetKeyPairGenerator(Curve.Ed25519).keyID("signing").generate();

        assertThatThrownBy(() -> Keyring.of(ed25519)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_KEY_MUST_BE_X25519);
    }

    @Test
    @DisplayName("a key indexed under a key id other than its own is rejected, failing closed")
    void whenKeyIndexedUnderForeignKeyIdThenThrows() {
        val inconsistent = Map.of("wrong-id", keyA);
        assertThatThrownBy(() -> keyring(inconsistent)).isInstanceOf(SecretSealingException.class)
                .hasMessage(Keyring.ERROR_INCONSISTENT_KEY_ID.formatted("wrong-id", "a"));
    }

    @Test
    @DisplayName("a present key id resolves and an absent one yields empty")
    void whenKeyIdResolvedThenPresentOrEmpty() {
        val ring = Keyring.of(keyA);
        assertThat(ring).satisfies(actual -> {
            assertThat(actual.privateKeyFor("a")).isPresent();
            assertThat(actual.privateKeyFor("b")).isEmpty();
            assertThat(actual.toString()).contains("a").doesNotContain(keyA.toJSONString());
        });
    }

    private static Keyring keyring(Map<String, OctetKeyPair> keys) {
        return new Keyring(keys);
    }
}
