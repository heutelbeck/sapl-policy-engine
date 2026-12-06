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
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import io.sapl.functions.libraries.crypto.EdDsaJwsVerifier;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.ArrayValue;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.NullValue;
import io.sapl.api.model.NumberValue;
import io.sapl.api.model.ObjectValue;
import io.sapl.api.stream.Stream;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.api.stream.Streams;
import io.sapl.api.stream.TimeScheduler;
import lombok.extern.slf4j.Slf4j;
import lombok.val;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.cfg.JsonNodeFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.security.Key;
import java.security.PublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Optional;

/**
 * Policy Information Point for validating and monitoring JSON Web Tokens.
 * <p>
 * Tokens are read from subscription secrets for security. Public key
 * configuration is read from policy variables. The PIP supports RSA, EC, and
 * HMAC via Nimbus DefaultJWSVerifierFactory, plus EdDSA (Ed25519, Ed448) via a
 * JDK-native {@link EdDsaJwsVerifier}.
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
    static final long MAX_REASONABLE_EPOCH_SECONDS = 253_402_300_799L;

    /**
     * Upper bound on how far ahead an expiration or maturity transition may be
     * scheduled. The scheduler converts the delay to nanoseconds, and
     * {@link java.time.Duration#toNanos()} overflows for delays beyond roughly
     * 292 years. A delay beyond this bound is treated as never firing, so the
     * token simply stays in its current validity state.
     */
    static final long MAX_SCHEDULABLE_DELAY_MILLIS = 100L * 365 * 24 * 60 * 60 * 1000;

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

            Tokens are verified against all standard JWS algorithms:
            * RSA: RS256, RS384, RS512, PS256, PS384, PS512
            * ECDSA: ES256, ES384, ES512
            * HMAC: HS256, HS384, HS512
            * EdDSA: Ed25519 and Ed448

            Public keys for signature verification are sourced from:
            * A whitelist of trusted keys configured in policy variables
            * A remote key server that provides public keys on demand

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
                    "uri": "https://authz-server:9000/public-key/{kid}",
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
            keyed by the token's key ID. The URI must use `https`: a key fetched over plain `http` can be
            substituted by a network attacker who could then forge tokens this PIP would accept as trusted.
            A non-`https` URI is rejected and the token is treated as untrusted. For local development only,
            set `"allowInsecureHttp": true` in `publicKeyServer` to permit an `http` URI. This is logged with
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
            * `EXPIRED`: Token has passed its expiration time
            * `IMMATURE`: Token has not yet reached its not-before time
            * `NEVER_VALID`: Token's not-before time is after its expiration time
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

    private static final JsonNodeFactory JSON   = JsonNodeFactory.instance;
    private static final JsonMapper      MAPPER = JsonMapper
            .builder(JsonFactory.builder().streamReadConstraints(ValueJsonMarshaller.STREAM_READ_CONSTRAINTS).build())
            .enable(JsonNodeFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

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
     * decoded header, payload, a boolean {@code valid} flag, and the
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
                return value.longValue();
            }
        }
        return DEFAULT_CLOCK_SKEW_SECONDS;
    }

    private long resolveMaxTokenLifetimeSeconds(AttributeAccessContext ctx) {
        val jwtConfig = ctx.variables().get(JWT_KEY);
        if (jwtConfig instanceof ObjectValue jwtConfigObj) {
            val maxValue = jwtConfigObj.get(MAX_TOKEN_LIFETIME_SECONDS_KEY);
            if (maxValue instanceof NumberValue(var value)) {
                return value.longValue();
            }
        }
        return 0L;
    }

    private Stream<Value> tokenFromSecrets(String secretsKey, AttributeAccessContext ctx) {
        val tokenValue = ctx.subscriptionSecrets().expose().get(secretsKey);

        if (!(tokenValue instanceof TextValue(String value))) {
            return Streams.just(buildTokenValue(null, ValidityState.MISSING_TOKEN));
        }

        SignedJWT signedJwt;
        try {
            signedJwt = SignedJWT.parse(value);
        } catch (ParseException e) {
            return Streams.just(buildTokenValue(null, ValidityState.MALFORMED));
        }

        val parsedToken = extractParsedToken(signedJwt);
        // Defer signature validation (which may perform a blocking key-server
        // fetch) off the invoke() body. invoke() runs under the broker's lock, so
        // blocking here would stall every attribute subscription PDP-wide. The
        // deferred factory runs on a virtual thread once the stream is consumed.
        return Streams.defer(() -> Streams.map(validityStateStream(signedJwt, ctx),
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

    private ParsedToken extractParsedToken(SignedJWT signedJwt) {
        val payload = exactTree(signedJwt.getPayload().toJSONObject(), signedJwt.getPayload().toString());

        ifPresentReplaceEpochFieldWithIsoTime(payload, "nbf");
        ifPresentReplaceEpochFieldWithIsoTime(payload, "exp");
        ifPresentReplaceEpochFieldWithIsoTime(payload, "iat");

        val header = signedJwt.getHeader();
        return new ParsedToken(admitted(exactTree(header.toJSONObject(), header.getParsedBase64URL().decodeToString())),
                admitted(payload));
    }

    // A tree the value model does not admit is not exposed, as JSON that is no object.
    private static Value admitted(JsonNode tree) {
        val value = ValueJsonMarshaller.fromJsonNode(tree);
        if (value instanceof ErrorValue) {
            return Value.NULL;
        }
        return value;
    }

    // The JOSE library reads numbers as double. Only JSON it accepted as an
    // object is read again, as a tree that keeps the numbers as written.
    private static JsonNode exactTree(Map<String, Object> accepted, String json) {
        if (accepted == null) {
            return JSON.nullNode();
        }
        try {
            return MAPPER.readTree(json);
        } catch (JacksonException e) {
            return JSON.nullNode();
        }
    }

    private void ifPresentReplaceEpochFieldWithIsoTime(JsonNode payload, String key) {
        // canConvertToLong guards asLong(), which throws on a numeric value outside
        // 64-bit long range (e.g. a hostile out-of-range or non-finite exp/nbf/iat).
        if (!(payload.isObject() && payload.has(key) && payload.get(key).isNumber()
                && payload.get(key).canConvertToLong())) {
            return;
        }

        val epochSeconds = payload.get(key).asLong();
        if (epochSeconds < 0 || epochSeconds > MAX_REASONABLE_EPOCH_SECONDS) {
            return;
        }

        val isoString = Instant.ofEpochSecond(epochSeconds).toString();
        ((ObjectNode) payload).set(key, JSON.stringNode(isoString));
    }

    private Stream<Value> validityStateStream(SignedJWT signedJwt, AttributeAccessContext ctx) {
        JWTClaimsSet claims;
        try {
            claims = signedJwt.getJWTClaimsSet();
        } catch (ParseException e) {
            return Streams.just(stateValue(ValidityState.MALFORMED));
        }

        if (!hasCompatibleClaims(signedJwt)) {
            return Streams.just(stateValue(ValidityState.INCOMPATIBLE));
        }

        if (!hasRequiredClaims(signedJwt)) {
            return Streams.just(stateValue(ValidityState.INCOMPLETE));
        }

        val signatureValid = validateSignature(signedJwt, ctx);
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

    private boolean validateSignature(SignedJWT signedJwt, AttributeAccessContext ctx) {
        val jwtConfig = ctx.variables().get(JWT_KEY);
        if (!(jwtConfig instanceof ObjectValue jwtConfigObj)) {
            log.error(ERROR_JWT_CONFIG_MISSING);
            return false;
        }

        val keyId = signedJwt.getHeader().getKeyID();

        var publicKey       = Optional.<Key>empty();
        var isFromWhitelist = false;
        val whitelist       = jwtConfigObj.get(WHITELIST_VARIABLES_KEY);
        if (whitelist instanceof ObjectValue whitelistObj && whitelistObj.containsKey(keyId)) {
            val keyValue = whitelistObj.get(keyId);
            val key      = JWTEncodingDecodingUtils.jsonNodeToKey(ValueJsonMarshaller.toJsonNode(keyValue));
            if (key.isPresent()) {
                publicKey       = key;
                isFromWhitelist = true;
            }
        }

        String keyServerUri   = null;
        long   cacheTtlMillis = 0L;
        if (publicKey.isEmpty()) {
            val jPublicKeyServer = jwtConfigObj.get(PUBLIC_KEY_VARIABLES_KEY);
            if (null == jPublicKeyServer) {
                return false;
            }
            try {
                val jServerNode = ValueJsonMarshaller.toJsonNode(jPublicKeyServer);
                keyServerUri   = JWTKeyProvider.resolveKeyServerUri(jServerNode, keyId);
                cacheTtlMillis = JWTKeyProvider.cachingTtlMillis(jServerNode);
                publicKey      = keyProvider.provide(keyId, jServerNode);
            } catch (JWTKeyProvider.CachingException e) {
                log.error(ERROR_KEY_PROVIDER_CONFIG_FAIL, e.getLocalizedMessage());
                return false;
            }
        }

        if (publicKey.isEmpty()) {
            return false;
        }

        return verifySignatureOf(keyId, signedJwt, publicKey.get(), isFromWhitelist, keyServerUri, cacheTtlMillis);
    }

    private boolean verifySignatureOf(String keyId, SignedJWT signedJwt, Key key, boolean isFromWhitelist,
            String keyServerUri, long cacheTtlMillis) {
        try {
            JWSVerifier verifier = verifierFor(signedJwt.getHeader(), key);
            val         isValid  = signedJwt.verify(verifier);
            if (isValid && !isFromWhitelist && null != keyServerUri) {
                keyProvider.cache(keyServerUri, keyId, key, cacheTtlMillis);
            }
            return isValid;
        } catch (JOSEException e) {
            return false;
        }
    }

    /**
     * Builds the JWS verifier for the token's algorithm. RSA, EC, and HMAC are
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

    private Stream<Value> validateTime(JWTClaimsSet claims, long clockSkewSeconds, long maxTokenLifetimeSeconds) {
        val notBeforeDate  = claims.getNotBeforeTime();
        val expirationDate = claims.getExpirationTime();
        val notBefore      = null == notBeforeDate ? null : notBeforeDate.toInstant();
        val expirationTime = null == expirationDate ? null : expirationDate.toInstant();
        val now            = clock.instant();
        val skewMillis     = clockSkewSeconds * 1000L;

        if (isNeverValid(notBefore, expirationTime, claims, now, maxTokenLifetimeSeconds)) {
            return Streams.just(stateValue(ValidityState.NEVER_VALID));
        }

        val expWithSkew = null != expirationTime ? saturatingAdd(expirationTime.toEpochMilli(), skewMillis) : 0L;
        val nbfWithSkew = null != notBefore ? notBefore.toEpochMilli() - skewMillis : 0L;

        if (null != expirationTime && expWithSkew < now.toEpochMilli()) {
            return Streams.just(stateValue(ValidityState.EXPIRED));
        }

        return buildValidityTimeline(notBefore, expirationTime, now, nbfWithSkew, expWithSkew);
    }

    private static boolean isNeverValid(Instant notBefore, Instant expirationTime, JWTClaimsSet claims, Instant now,
            long maxTokenLifetimeSeconds) {
        if (null != notBefore && null != expirationTime && notBefore.isAfter(expirationTime)) {
            return true;
        }

        if (maxTokenLifetimeSeconds > 0 && null != expirationTime) {
            val issueDate         = claims.getIssueTime();
            val referenceMillis   = null != issueDate ? issueDate.toInstant().toEpochMilli() : now.toEpochMilli();
            val lifetimeMillis    = expirationTime.toEpochMilli() - referenceMillis;
            val maxLifetimeMillis = maxTokenLifetimeSeconds * 1000L;
            return lifetimeMillis > maxLifetimeMillis;
        }
        return false;
    }

    private Stream<Value> buildValidityTimeline(Instant notBefore, Instant expirationTime, Instant now,
            long nbfWithSkew, long expWithSkew) {
        if (null != notBefore && nbfWithSkew > now.toEpochMilli()) {
            val nbfInstant = Instant.ofEpochMilli(nbfWithSkew);
            if (null == expirationTime) {
                return Streams.concat(Streams.just(stateValue(ValidityState.IMMATURE)),
                        Streams.scheduledAt(stateValue(ValidityState.VALID), nbfInstant, scheduler));
            }
            val expInstant = Instant.ofEpochMilli(expWithSkew);
            if (isBeyondSchedulingHorizon(expInstant, now)) {
                return Streams.concat(Streams.just(stateValue(ValidityState.IMMATURE)),
                        Streams.scheduledAt(stateValue(ValidityState.VALID), nbfInstant, scheduler));
            }
            return Streams.concat(Streams.just(stateValue(ValidityState.IMMATURE)),
                    Streams.scheduledAt(stateValue(ValidityState.VALID), nbfInstant, scheduler),
                    Streams.scheduledAt(stateValue(ValidityState.EXPIRED), expInstant, scheduler));
        }

        if (null == expirationTime) {
            return Streams.just(stateValue(ValidityState.VALID));
        }

        return validThenExpiredAt(Instant.ofEpochMilli(expWithSkew), now);
    }

    private Stream<Value> validThenExpiredAt(Instant expiry, Instant now) {
        if (isBeyondSchedulingHorizon(expiry, now)) {
            return Streams.just(stateValue(ValidityState.VALID));
        }
        return Streams.concat(Streams.just(stateValue(ValidityState.VALID)),
                Streams.scheduledAt(stateValue(ValidityState.EXPIRED), expiry, scheduler));
    }

    private static boolean isBeyondSchedulingHorizon(Instant when, Instant now) {
        return when.toEpochMilli() - now.toEpochMilli() > MAX_SCHEDULABLE_DELAY_MILLIS;
    }

    private static long saturatingAdd(long a, long b) {
        val result = a + b;
        if (((a ^ result) & (b ^ result)) < 0) {
            return Long.MAX_VALUE;
        }
        return result;
    }

    private boolean hasRequiredClaims(SignedJWT jwt) {
        val keyId = jwt.getHeader().getKeyID();
        return null != keyId && !keyId.isBlank();
    }

    private boolean hasCompatibleClaims(SignedJWT jwt) {
        val header = jwt.getHeader();
        return null == header.getCriticalParams();
    }
}
