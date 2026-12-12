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

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.factories.DefaultJWSVerifierFactory;
import com.nimbusds.jose.proc.JWSVerifierFactory;
import com.nimbusds.jose.util.Base64URL;
import io.sapl.functions.libraries.crypto.EdDsaJwsVerifier;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.stream.Stream;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.stream.Streams;
import io.sapl.api.stream.TimeScheduler;
import io.sapl.attributes.libraries.JWTToken.TimeClaims;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.Key;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;

/**
 * Policy Information Point for validating and monitoring JSON Web Tokens.
 * <p>
 * Tokens are read from subscription secrets for security. Public key
 * configuration is read from policy variables. The PIP supports RSA and EC via
 * Nimbus DefaultJWSVerifierFactory, plus EdDSA (Ed25519, Ed448) via a
 * JDK-native {@link EdDsaJwsVerifier}. A token signed with HS256, HS384 or
 * HS512 is never trusted, because the PIP knows public keys only.
 */
@Slf4j
@PolicyInformationPoint(name = JWTPolicyInformationPoint.NAME, description = JWTPolicyInformationPoint.DESCRIPTION, pipDocumentation = JWTPolicyInformationPoint.DOCUMENTATION)
public class JWTPolicyInformationPoint {

    public static final String CLOCK_SKEW_SECONDS_KEY         = "clockSkewSeconds";
    public static final String JWT_KEY                        = "jwt";
    public static final String MAX_TOKEN_LIFETIME_SECONDS_KEY = "maxTokenLifetimeSeconds";
    public static final String NAME                           = JWT_KEY;
    public static final String DESCRIPTION                    = "Policy Information Point for validating and monitoring JSON Web Tokens (JWT). Tokens are read securely from subscription secrets. Attributes update automatically based on token lifecycle events such as maturity and expiration.";
    public static final String SECRETS_KEY                    = "secretsKey";
    public static final String PUBLIC_KEY_VARIABLES_KEY       = "publicKeyServer";
    public static final String WHITELIST_VARIABLES_KEY        = "whitelist";

    static final long DEFAULT_CLOCK_SKEW_SECONDS   = 0L;
    static final int  MIN_RSA_KEY_SIZE_BITS        = 2048;
    static final long MAX_REASONABLE_EPOCH_SECONDS = 253_402_300_799L;

    public static final String DOCUMENTATION = """
            This Policy Information Point validates JSON Web Tokens and monitors their validity state over time.

            JWT tokens are read securely from subscription secrets, never from the policy evaluation context.
            Public key configuration is read from policy variables.

            **Token Access**

            Use the `<jwt.token>` environment attribute to access token data:

            ```sapl
            policy "require valid jwt"
            permit
              <jwt.token>.valid;
            ```

            ```sapl
            policy "role check"
            permit action == "admin:action";
              "admin" in <jwt.token>.payload.roles;
              <jwt.token>.validity == "VALID";
            ```

            The attribute returns an object with:
            * `header`: Decoded JWT header (algorithm, key ID, etc.)
            * `payload`: Decoded JWT payload with time claims converted to ISO-8601
            * `scopeArray`: Array of the scope names in the claim `scope`, or in `scp` if `scope` is missing or null
            * `valid`: Boolean indicating current validity
            * `validity`: Detailed validity state string

            **Scopes**

            ```sapl
            policy "admin scope"
            permit
              <jwt.token>.valid;
              "admin" in <jwt.token>.scopeArray;
            ```

            A text claim is split at spaces, an array claim is taken as it is, and without either claim `scopeArray`
            is empty. Like `payload`, it is also filled for an expired, untrusted or otherwise invalid token that can
            be read. A negated test such as `!("blocked" in <jwt.token>.scopeArray)` is true when the claim is missing
            or malformed.

            **Signature Verification**

            The signature of a token is verified for these algorithms:
            * RSA: RS256, RS384, RS512, PS256, PS384, PS512
            * ECDSA: ES256, ES384, ES512
            * EdDSA: Ed25519 and Ed448

            A token signed with HS256, HS384 or HS512 is never trusted, because the PIP knows public keys only.
            The signature of an RSA key below 2048 bits is never trusted.

            Public keys for signature verification are sourced from:
            * A whitelist of trusted keys configured in policy variables
            * A remote key server that provides public keys on demand

            A key id with an entry in the whitelist is pinned to that entry. The key server is not asked for
            it, also where the entry is no key.

            **Time-based Validation**

            Tokens are validated against time claims:
            * `nbf` (not before): Token becomes valid at this timestamp
            * `exp` (expiration): Token becomes invalid at this timestamp

            Validity states transition automatically, triggering policy re-evaluation.

            **Configuration**

            Configure through policy variables in `pdp.json`:

            ```json
            {
              "variables": {
                "jwt": {
                  "secretsKey": "jwt",
                  "clockSkewSeconds": 60,
                  "publicKeyServer": {
                    "url": "https://authz-server:9000/public-key/{kid}",
                    "method": "GET",
                    "keyCachingTtlMillis": 300000
                  },
                  "whitelist": {
                    "key-id-1": "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEA..."
                  }
                }
              }
            }
            ```

            The `publicKeyServer` field configures a remote endpoint that serves public keys on demand,
            keyed by the token's key ID. The URL must use `https`: a key fetched over plain `http` can be
            substituted by a network attacker who could then forge tokens this PIP would accept as trusted.
            A non-`https` URL is rejected and the token is treated as untrusted. For local development only,
            set `"allowInsecureTransport": true` in `publicKeyServer` to permit an `http` URL. This is logged with
            a prominent warning and must never be used in production. TLS authenticates the key server and
            protects the keys in transit. Keys in the `whitelist` are configured locally and are not affected.

            The `secretsKey` field specifies which key in subscription secrets holds the JWT token.
            Defaults to `"jwt"` if omitted.

            The `clockSkewSeconds` field specifies clock skew tolerance in seconds for time claim
            validation (RFC 7519 recommends allowing some leeway). Defaults to 0 (exact comparison)
            if omitted. Set to 60 for typical server deployments.

            The `maxTokenLifetimeSeconds` field specifies the maximum allowed token lifetime in seconds.
            If set and the token's lifetime (`exp` minus `iat`, or `exp` minus now if `iat` is absent)
            exceeds this value, the token is treated as `NEVER_VALID`. Defaults to 0 (disabled) if omitted.

            **Validity States**

            * `VALID`: Token signature is trusted and time claims are satisfied
            * `EXPIRED`: Token has reached its expiration time
            * `IMMATURE`: Token has not yet reached its not-before time
            * `NEVER_VALID`: Token's not-before time is after its expiration time, or its lifetime exceeds
              `maxTokenLifetimeSeconds`
            * `UNTRUSTED`: Signature verification failed or public key unavailable
            * `INCOMPATIBLE`: Token has critical header parameters
            * `INCOMPLETE`: Required claims (key ID) are missing
            * `MALFORMED`: Token is not a valid JWT structure
            * `MISSING_TOKEN`: No token found under the configured secrets key

            **Limitations**

            * Only JWS (JSON Web Signature, RFC 7515) tokens are supported. JWE (JSON Web
              Encryption, RFC 7516) tokens are not supported. JWE encrypts the token payload
              for confidentiality and uses a fundamentally different structure (5 parts instead
              of 3) requiring private decryption keys. Attempting to use a JWE token will
              result in `MALFORMED` validity state. JWE adoption is low as most deployments
              rely on TLS for transport confidentiality.
            * Token revocation is not checked. JWTs are validated statelessly based on
              cryptographic signature and time claims only. A revoked token remains valid
              from this PIP's perspective until it expires. Applications requiring revocation
              checks should use OAuth2 Token Introspection (RFC 7662) at the application
              layer or a dedicated introspection PIP.
            * Audience (`aud`) and issuer (`iss`) claims are not validated by the PIP.
              These are exposed in `<jwt.token>.payload` for policy authors to check
              directly in policy conditions.
            """;

    static final String ERROR_JWT_CONFIG_MISSING       = "The key 'jwt' with the configuration of public key server and key whitelist is missing from variables. All JWT tokens will be treated as if the signatures could not be validated.";
    static final String ERROR_KEY_PROVIDER_CONFIG_FAIL = "Key provider rejected the key-server configuration: {}";

    private static final BigDecimal  MAX_REASONABLE_EPOCH_SECONDS_AS_NUMBER = BigDecimal
            .valueOf(MAX_REASONABLE_EPOCH_SECONDS);
    private static final Set<String> TIME_CLAIMS                            = Set.of("nbf", "exp", "iat");

    private static final JWSVerifierFactory VERIFIER_FACTORY = new DefaultJWSVerifierFactory();

    /**
     * Possible states of validity a JWT can have.
     */
    public enum ValidityState {
        /** The JWT is valid. */
        VALID,
        /** The JWT has expired. */
        EXPIRED,
        /** The JWT expires before it becomes valid, so it is never valid. */
        NEVER_VALID,
        /** The JWT will become valid in the future. */
        IMMATURE,
        /** The JWT's signature does not match. */
        UNTRUSTED,
        /** The JWT has critical header parameters. */
        INCOMPATIBLE,
        /** The JWT is missing required fields. */
        INCOMPLETE,
        /** The token is not a JWT. */
        MALFORMED,
        /** No token was found under the configured secrets key. */
        MISSING_TOKEN
    }

    private final JWTRateLimitedLog limitedLog = new JWTRateLimitedLog(log);

    private final JWTKeyProvider keyProvider;
    private final Clock          clock;
    private final TimeScheduler  scheduler;

    /**
     * Constructor.
     *
     * @param keyProvider the JWT key provider
     * @param clock the clock used for time-claim validation and boundary scheduling
     * @param scheduler the scheduler used for IMMATURE -> VALID -> EXPIRED
     * transitions
     */
    public JWTPolicyInformationPoint(JWTKeyProvider keyProvider, Clock clock, TimeScheduler scheduler) {
        this.keyProvider = keyProvider;
        this.clock       = clock;
        this.scheduler   = scheduler;
    }

    /**
     * Reads a JWT from subscription secrets using the configured
     * default secrets key and emits an {@link ObjectValue} carrying the
     * decoded header, payload, a Boolean {@code valid} flag, and the
     * current {@link ValidityState}. The stream re-emits as the token
     * transitions through IMMATURE, VALID, and EXPIRED.
     *
     * @param ctx the attribute access context (variables, subscription secrets)
     * @return a stream of token-state {@link ObjectValue}s
     */
    @EnvironmentAttribute(docs = """
            ```<jwt.token>``` reads a JWT from subscription secrets using the configured default secrets key
            and returns an object containing the decoded token data and its current validity state.

            The returned object has the structure:
            ```json
            {
              "header": { "kid": "key-1", "alg": "RS256" },
              "payload": { "sub": "user123", "roles": ["admin"], "scope": "read write", "exp": "2026-02-15T..." },
              "scopeArray": ["read", "write"],
              "valid": true,
              "validity": "VALID"
            }
            ```

            Time claims (nbf, exp, iat) are converted from epoch seconds to ISO-8601 timestamps.

            The stream re-emits automatically when the token transitions between validity states
            (IMMATURE -> VALID -> EXPIRED).

            Example:
            ```sapl
            policy "require valid jwt"
            permit
              <jwt.token>.valid;
            ```

            Example with claims:
            ```sapl
            policy "admin access"
            permit action == "admin:action";
              "admin" in <jwt.token>.payload.roles;
            ```
            """)
    public Stream<Value> token(AttributeAccessContext ctx) {
        return tokenFromSecrets(resolveSecretsKey(ctx), ctx);
    }

    /**
     * Reads a JWT from subscription secrets using {@code secretsKeyName}
     * as the key, otherwise behaves like {@link #token(AttributeAccessContext)}.
     *
     * @param ctx the attribute access context (variables, subscription secrets)
     * @param secretsKeyName the name of the secrets entry holding the token.
     * Falls back to the default {@code "jwt"} key when {@code null}
     * @return a stream of token-state {@link ObjectValue}s
     */
    @EnvironmentAttribute(docs = """
            ```<jwt.token(TEXT secretsKeyName)>``` reads a JWT from subscription secrets using the specified
            key name and returns an object containing the decoded token data and its current validity state.

            This overload allows reading tokens stored under a custom key in subscription secrets.

            Example:
            ```sapl
            policy "access token check"
            permit
              <jwt.token("accessToken")>.valid;
            ```
            """)
    public Stream<Value> token(AttributeAccessContext ctx, TextValue secretsKeyName) {
        val key = secretsKeyName != null ? secretsKeyName.value() : JWT_KEY;
        return tokenFromSecrets(key, ctx);
    }

    private String resolveSecretsKey(AttributeAccessContext ctx) {
        val jwtConfig = ctx.variables().get(JWT_KEY);
        if (jwtConfig instanceof ObjectValue jwtConfigObj) {
            val secretsKeyValue = jwtConfigObj.get(SECRETS_KEY);
            if (secretsKeyValue instanceof TextValue(var value)) {
                return value;
            }
        }
        return JWT_KEY;
    }

    private long resolveClockSkewSeconds(AttributeAccessContext ctx) {
        val jwtConfig = ctx.variables().get(JWT_KEY);
        if (jwtConfig instanceof ObjectValue jwtConfigObj) {
            val skewValue = jwtConfigObj.get(CLOCK_SKEW_SECONDS_KEY);
            if (skewValue instanceof NumberValue(var value)) {
                return JWTValidityTimeline.wholeSecondsOf(value);
            }
        }
        return DEFAULT_CLOCK_SKEW_SECONDS;
    }

    private long resolveMaxTokenLifetimeSeconds(AttributeAccessContext ctx) {
        val jwtConfig = ctx.variables().get(JWT_KEY);
        if (jwtConfig instanceof ObjectValue jwtConfigObj) {
            val maxValue = jwtConfigObj.get(MAX_TOKEN_LIFETIME_SECONDS_KEY);
            if (maxValue instanceof NumberValue(var value)) {
                return JWTValidityTimeline.wholeSecondsOf(value);
            }
        }
        return 0L;
    }

    private Stream<Value> tokenFromSecrets(String secretsKey, AttributeAccessContext ctx) {
        val tokenValue = ctx.subscriptionSecrets().expose().get(secretsKey);

        if (!(tokenValue instanceof TextValue(String value))) {
            return Streams.just(buildTokenValue(null, ValidityState.MISSING_TOKEN));
        }

        val read = JWTToken.read(value);
        if (read.isEmpty()) {
            return Streams.just(buildTokenValue(null, ValidityState.MALFORMED));
        }

        val token       = read.get();
        val parsedToken = new ParsedToken(token.header(), exposedPayloadOf(token));
        // Defer signature validation (which may perform a blocking key-server
        // fetch) off the invoke() body. invoke() runs under the broker's lock, so
        // blocking here would stall every attribute subscription PDP-wide. The
        // deferred factory runs on a virtual thread once the stream is consumed.
        return Streams.defer(() -> Streams.map(validityStateStream(token, ctx),
                state -> buildTokenValue(parsedToken, asState(state))));
    }

    private static ValidityState asState(Value v) {
        return v instanceof TextValue(var name) ? ValidityState.valueOf(name) : ValidityState.MALFORMED;
    }

    private Value buildTokenValue(ParsedToken parsedToken, ValidityState state) {
        val builder = ObjectValue.builder();

        if (parsedToken != null) {
            builder.put("header", parsedToken.header());
            builder.put("payload", parsedToken.payload());
        } else {
            builder.put("header", Value.EMPTY_OBJECT);
            builder.put("payload", Value.EMPTY_OBJECT);
        }

        builder.put("scopeArray", parsedToken != null ? scopeArray(parsedToken.payload()) : Value.EMPTY_ARRAY);
        builder.put("valid", Value.of(ValidityState.VALID == state));
        builder.put("validity", Value.of(state.toString()));

        return builder.build();
    }

    /** The scope names of a payload. The claim {@code scp} counts only if there is no claim {@code scope}. */
    private static Value scopeArray(Value payload) {
        if (!(payload instanceof ObjectValue claims)) {
            return Value.EMPTY_ARRAY;
        }
        var scope = claims.getOrDefault("scope", Value.NULL);
        if (scope instanceof NullValue) {
            scope = claims.getOrDefault("scp", Value.NULL);
        }
        return switch (scope) {
        case NullValue ignored   -> Value.EMPTY_ARRAY;
        case ArrayValue names    -> names;
        case TextValue(var text) -> Value.ofArray(
                Arrays.stream(text.split(" ")).filter(name -> !name.isEmpty()).map(Value::of).toArray(Value[]::new));
        default                  -> Value.ofArray(scope);
        };
    }

    private record ParsedToken(Value header, Value payload) {}

    // A payload that is no JSON object is not exposed.
    private static Value exposedPayloadOf(JWTToken token) {
        val payload = token.payload();
        if (null == payload) {
            return Value.NULL;
        }
        val exposed = ObjectValue.builder();
        payload.forEach((name, claim) -> exposed.put(name, TIME_CLAIMS.contains(name) ? asTimestamp(claim) : claim));
        return exposed.build();
    }

    // A time claim as a timestamp, where it is a whole number of seconds from the
    // epoch through the year 9999. Any other claim stays as it is.
    private static Value asTimestamp(Value claim) {
        if (!(claim instanceof NumberValue(var seconds)) || seconds.signum() < 0
                || seconds.compareTo(MAX_REASONABLE_EPOCH_SECONDS_AS_NUMBER) > 0
                || seconds.stripTrailingZeros().scale() > 0) {
            return claim;
        }
        return Value.of(Instant.ofEpochSecond(seconds.longValueExact()).toString());
    }

    private Stream<Value> validityStateStream(JWTToken token, AttributeAccessContext ctx) {
        val claims = token.claims();
        if (null == claims) {
            return Streams.just(stateValue(ValidityState.MALFORMED));
        }

        if (token.namesCriticalParameters()) {
            return Streams.just(stateValue(ValidityState.INCOMPATIBLE));
        }

        val keyId = token.keyId();
        if (null == keyId || keyId.isBlank()) {
            return Streams.just(stateValue(ValidityState.INCOMPLETE));
        }

        val signatureValid = validateSignature(token, keyId, ctx);
        if (!signatureValid) {
            return Streams.just(stateValue(ValidityState.UNTRUSTED));
        }

        val clockSkewSeconds        = resolveClockSkewSeconds(ctx);
        val maxTokenLifetimeSeconds = resolveMaxTokenLifetimeSeconds(ctx);
        return validateTime(claims, clockSkewSeconds, maxTokenLifetimeSeconds);
    }

    private static Value stateValue(ValidityState state) {
        return Value.of(state.toString());
    }

    private boolean validateSignature(JWTToken token, String keyId, AttributeAccessContext ctx) {
        val jwtConfig = ctx.variables().get(JWT_KEY);
        if (!(jwtConfig instanceof ObjectValue jwtConfigObj)) {
            limitedLog.error(ERROR_JWT_CONFIG_MISSING);
            return false;
        }

        // A key id with an entry in the whitelist is pinned to that entry. The key
        // server is not asked for another key, also where the entry is no key.
        val whitelist = jwtConfigObj.get(WHITELIST_VARIABLES_KEY);
        if (whitelist instanceof ObjectValue whitelistObj && whitelistObj.containsKey(keyId)) {
            val key = JWTEncodingDecodingUtils.jsonNodeToKey(ValueJsonMarshaller.toJsonNode(whitelistObj.get(keyId)));
            return key.isPresent() && isSignedWith(token, key.get());
        }

        val jPublicKeyServer = jwtConfigObj.get(PUBLIC_KEY_VARIABLES_KEY);
        if (null == jPublicKeyServer) {
            return false;
        }
        try {
            val jServerNode = ValueJsonMarshaller.toJsonNode(jPublicKeyServer);
            val key         = keyProvider.provide(keyId, jServerNode);
            if (key.isEmpty() || !isSignedWith(token, key.get())) {
                return false;
            }
            val keyServerUrl = JWTKeyProvider.resolveKeyServerUrl(jServerNode, keyId);
            if (null != keyServerUrl) {
                keyProvider.cache(keyServerUrl, keyId, key.get(), JWTKeyProvider.cachingTtlMillis(jServerNode));
            }
            return true;
        } catch (JWTKeyProvider.CachingException e) {
            limitedLog.error(ERROR_KEY_PROVIDER_CONFIG_FAIL, e.getLocalizedMessage());
            return false;
        }
    }

    private static boolean isSignedWith(JWTToken token, Key key) {
        // RFC 7797 section 7: a JWT must not declare its payload as not encoded.
        // RFC 7518 sections 3.3 and 3.5: an RSA key has 2048 bits or more.
        if (token.hasUnencodedPayload()
                || key instanceof RSAPublicKey rsaKey && rsaKey.getModulus().bitLength() < MIN_RSA_KEY_SIZE_BITS) {
            return false;
        }
        try {
            val header   = new JWSHeader(JWSAlgorithm.parse(token.algorithm()));
            val verifier = verifierFor(header, key);
            return verifier.verify(header, token.signingInput().getBytes(StandardCharsets.UTF_8),
                    new Base64URL(token.signature()));
        } catch (JOSEException e) {
            return false;
        }
    }

    /**
     * Builds the JWS verifier for the token's algorithm. RSA and EC are
     * delegated to Nimbus' {@link DefaultJWSVerifierFactory}. EdDSA is handled by
     * {@link EdDsaJwsVerifier} (JDK-native, Ed25519 and Ed448), which Nimbus'
     * default factory does not cover without Google Tink.
     */
    private static JWSVerifier verifierFor(JWSHeader header, Key key) throws JOSEException {
        if (JWSAlgorithm.EdDSA.equals(header.getAlgorithm()) && key instanceof PublicKey publicKey) {
            return new EdDsaJwsVerifier(publicKey);
        }
        return VERIFIER_FACTORY.createJWSVerifier(header, key);
    }

    private Stream<Value> validateTime(TimeClaims claims, long clockSkewSeconds, long maxTokenLifetimeSeconds) {
        val timeline = JWTValidityTimeline.of(claims, clockSkewSeconds, maxTokenLifetimeSeconds, clock.instant());
        val now      = Streams.just(stateValue(timeline.now()));
        if (!timeline.isSettled()) {
            // The token waits for a time no clock reaches. The stream tells nothing
            // more and stays open.
            return Streams.concat(now, Streams.fromCallback((emit, complete) -> () -> {}));
        }
        var told = now;
        for (val change : timeline.changes()) {
            told = Streams.concat(told, Streams.scheduledAt(stateValue(change.state()), change.when(), scheduler));
        }
        return told;
    }

}
