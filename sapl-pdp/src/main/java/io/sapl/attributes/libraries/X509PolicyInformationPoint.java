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

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.model.BooleanValue;
import io.sapl.api.stream.Stream;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Streams;
import io.sapl.api.stream.TimeScheduler;
import io.sapl.functions.libraries.crypto.CertificateUtils;
import io.sapl.functions.libraries.crypto.CryptoException;
import lombok.RequiredArgsConstructor;
import lombok.val;

import java.security.cert.CertificateException;
import java.time.Clock;
import java.time.Instant;

/**
 * Policy Information Point for reactive X.509 certificate validity monitoring.
 * <p>
 * Provides entity attributes that emit boolean values reflecting the current
 * validity state of an X.509 certificate, automatically transitioning when the
 * certificate reaches its notBefore or notAfter boundaries.
 *
 * @see io.sapl.functions.libraries.X509FunctionLibrary
 */
@RequiredArgsConstructor
@PolicyInformationPoint(name = X509PolicyInformationPoint.NAME, description = X509PolicyInformationPoint.DESCRIPTION, pipDocumentation = X509PolicyInformationPoint.DOCUMENTATION)
public class X509PolicyInformationPoint {

    public static final String NAME        = "x509";
    public static final String DESCRIPTION = "Reactive certificate validity monitoring for X.509 certificates in mTLS and PKI scenarios.";

    public static final String DOCUMENTATION = """
            # X.509 Certificate Validity Monitoring

            This Policy Information Point reactively monitors the validity state of X.509
            certificates. Attributes emit boolean values that automatically update when
            a certificate transitions between validity states at its notBefore and notAfter
            boundaries.

            ## Validity States and Transitions

            A certificate progresses through up to three states:

            * **Not yet valid** (before notBefore): `isCurrentlyValid` emits `false`, `isExpired` emits `true`
            * **Valid** (from notBefore through notAfter, inclusive): `isCurrentlyValid` emits `true`, `isExpired` emits `false`
            * **Expired** (after notAfter): `isCurrentlyValid` emits `false`, `isExpired` emits `true`

            State transitions happen automatically at the exact boundary instants with zero
            polling overhead. Each transition triggers policy re-evaluation. The certificate is
            valid at the instant notAfter and expired at the first instant after it (RFC 5280,
            4.1.2.5).

            ## Reactive Behavior

            Example timeline for a certificate with notBefore=now+10s and notAfter=now+60s:
            * t=0s:  Emits false (not yet valid)
            * t=10s: Emits true (certificate became valid, policy re-evaluated)
            * first instant after t=60s: Emits false (certificate expired, policy re-evaluated)

            ## Usage Examples

            Require a valid client certificate for API access:
            ```sapl
            policy "require valid client cert"
            permit action == "api.call";
                subject.clientCertificate.<x509.isCurrentlyValid>;
            ```

            Deny access when the certificate has expired:
            ```sapl
            policy "reject expired certs"
            deny
                subject.clientCertificate.<x509.isExpired>;
            ```

            ## Validity Before 1970

            The Java engine and the Rust engine of SAPL differ for a certificate whose notBefore
            or notAfter is before `1970-01-01T00:00:00Z`. The Java engine reads such a certificate.
            In the Rust engine it is an error for every function and attribute of `x509`, because
            the ASN.1 library of that engine counts time from 1970. Policies meant for both
            engines must not rely on such certificates.
            """;

    static final String ERROR_FAILED_TO_PARSE_CERTIFICATE = "Failed to parse certificate: %s";

    /**
     * Upper bound on how far ahead a validity transition may be scheduled. The
     * scheduler converts the delay to nanoseconds, and
     * {@link java.time.Duration#toNanos()} overflows for delays beyond roughly
     * 292 years. Certificates with a far-future boundary such as the RFC 5280
     * "no well-defined expiration" value 99991231235959Z are common for CA
     * roots. A boundary beyond this bound is treated as never reached, so the
     * certificate simply stays in its current validity state.
     */
    private static final long MAX_SCHEDULABLE_DELAY_MILLIS = 100L * 365 * 24 * 60 * 60 * 1000;

    private final Clock         clock;
    private final TimeScheduler scheduler;

    /**
     * Reactively monitors whether an X.509 certificate is currently within its
     * validity period.
     * <p>
     * Emits {@code true} when the current time is from the certificate's
     * notBefore through its notAfter, inclusive, and {@code false} otherwise.
     * Automatically transitions to {@code true} at notBefore and to {@code false}
     * at the first instant after notAfter.
     *
     * @param certPem the PEM-encoded X.509 certificate
     * @return a reactive stream of boolean values reflecting current validity
     */
    @Attribute(docs = """
            ```(TEXT certPem).<isCurrentlyValid>``` reactively monitors whether an X.509 certificate
            is currently within its validity period (between notBefore and notAfter).

            Emits `true` when the certificate is valid, `false` when it is not yet valid or has
            expired. Automatically transitions at the exact boundary instants, triggering policy
            re-evaluation with zero polling overhead.

            Example:
            ```sapl
            policy "require valid client cert"
            permit action == "api.call";
                subject.clientCertificate.<x509.isCurrentlyValid>;
            ```
            """)
    public Stream<Value> isCurrentlyValid(TextValue certPem) {
        try {
            val certificate = CertificateUtils.parseCertificate(certPem.value());
            val notBefore   = certificate.getNotBefore().toInstant();
            val notAfter    = certificate.getNotAfter().toInstant();
            // RFC 5280, 4.1.2.5: the validity period runs from notBefore through
            // notAfter, inclusive. The certificate is expired from the first instant
            // after notAfter that the clock can tell.
            val expiredFrom = notAfter.plusNanos(1);
            val now         = clock.instant();

            if (notAfter.isBefore(notBefore)) {
                return Streams.just(Value.FALSE);
            }

            if (now.isAfter(notAfter)) {
                return Streams.just(Value.FALSE);
            }

            if (now.isBefore(notBefore)) {
                if (isBeyondSchedulingHorizon(notBefore, now)) {
                    return Streams.just(Value.FALSE);
                }
                if (isBeyondSchedulingHorizon(notAfter, now)) {
                    return Streams.concat(Streams.just(Value.FALSE),
                            Streams.scheduledAt(Value.TRUE, notBefore, scheduler));
                }
                return Streams.concat(Streams.just(Value.FALSE), Streams.scheduledAt(Value.TRUE, notBefore, scheduler),
                        Streams.scheduledAt(Value.FALSE, expiredFrom, scheduler));
            }

            if (isBeyondSchedulingHorizon(notAfter, now)) {
                return Streams.just(Value.TRUE);
            }

            return Streams.concat(Streams.just(Value.TRUE), Streams.scheduledAt(Value.FALSE, expiredFrom, scheduler));

        } catch (CertificateException | CryptoException exception) {
            return Streams.error(ERROR_FAILED_TO_PARSE_CERTIFICATE.formatted(exception.getMessage()));
        }
    }

    /**
     * Reactively monitors whether an X.509 certificate has expired or is not
     * yet valid.
     * <p>
     * This is the logical inverse of {@link #isCurrentlyValid(TextValue)}.
     * Emits {@code true} when the certificate is outside its validity period,
     * and {@code false} when it is valid.
     *
     * @param certPem the PEM-encoded X.509 certificate
     * @return a reactive stream of boolean values reflecting expiration state
     */
    @Attribute(docs = """
            ```(TEXT certPem).<isExpired>``` reactively monitors whether an X.509 certificate
            has expired or is not yet valid. This is the inverse of `isCurrentlyValid`.

            Emits `true` when the certificate is outside its validity period (before notBefore
            or after notAfter), `false` when the certificate is valid. Automatically transitions
            at the exact boundary instants.

            Example:
            ```sapl
            policy "reject expired certs"
            deny
                subject.clientCertificate.<x509.isExpired>;
            ```
            """)
    public Stream<Value> isExpired(TextValue certPem) {
        return Streams.map(isCurrentlyValid(certPem), v -> v instanceof BooleanValue(var b) ? Value.of(!b) : v);
    }

    private static boolean isBeyondSchedulingHorizon(Instant when, Instant now) {
        return when.toEpochMilli() - now.toEpochMilli() > MAX_SCHEDULABLE_DELAY_MILLIS;
    }

}
