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

import com.heutelbeck.rustregex4j.IsMatch;
import com.heutelbeck.rustregex4j.Regex;
import io.sapl.api.functions.Function;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.model.ErrorValue;
import io.sapl.api.model.TextValue;
import io.sapl.api.model.Value;
import io.sapl.api.model.ValueJsonMarshaller;
import io.sapl.compiler.util.LinearRegex;
import io.sapl.functions.libraries.crypto.CertificateUtils;
import io.sapl.functions.libraries.crypto.CryptoException;
import io.sapl.functions.libraries.crypto.SubjectAlternativeName;
import lombok.val;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import javax.naming.NamingException;
import javax.naming.ldap.LdapName;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateEncodingException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Functions for making access control decisions based on X.509 certificate
 * properties in mutual TLS and client
 * certificate authentication scenarios.
 * <p>
 * Common use cases include verifying client certificates in mTLS connections,
 * implementing certificate pinning,
 * checking certificate validity during maintenance windows, and restricting
 * access based on certificate subjects or
 * SANs. All functions work with both PEM and DER encoded certificates.
 * <p>
 * Example for mTLS client authorization:
 *
 * <pre>{@code
 * policy "allow known clients"
 * permit action == "api.call";
 *   var clientCert = x509.parseCertificate(subject.clientCertificate);
 *   clientCert.subject =~ "O=Trusted Partners";
 *   x509.hasDnsName(subject.clientCertificate, resource.serviceName);
 * }</pre>
 */
@FunctionLibrary(name = X509FunctionLibrary.NAME, description = X509FunctionLibrary.DESCRIPTION, libraryDocumentation = X509FunctionLibrary.DOCUMENTATION)
public class X509FunctionLibrary {

    public static final String NAME          = "x509";
    public static final String DESCRIPTION   = "Functions for certificate-based access control in mTLS and PKI scenarios.";
    public static final String DOCUMENTATION = """
            # X.509 Certificate Functions

            Functions for certificate-based access control in mutual TLS (mTLS) and PKI
            scenarios. All functions accept PEM or DER encoded certificates.

            ## Function Categories

            | Category       | Functions                                            |
            |----------------|-----------------------------------------------------|
            | Parsing        | `parseCertificate`                                   |
            | Identity       | `extractSubjectDn`, `extractIssuerDn`, `extractCommonName` |
            | Metadata       | `extractSerialNumber`, `extractNotBefore`, `extractNotAfter` |
            | Fingerprinting | `extractFingerprint`, `matchesFingerprint`           |
            | SAN checks     | `extractSubjectAltNames`, `hasDnsName`, `hasIpAddress` |
            | Validity       | `isValidAt`                                          |

            ## mTLS Client Authorization

            Authorize API clients based on their certificate properties:

            ```sapl
            policy "allow trusted partners"
            permit
                action == "api:call";
                var cert = x509.parseCertificate(subject.clientCertificate);
                cert.subject =~ "O=Trusted Partners";
                subject.clientCertificate.<x509.isCurrentlyValid>;
            ```

            Example: `subject.clientCertificate` contains a PEM string. `parseCertificate`
            returns `{"subject": "CN=api-client,O=Trusted Partners,C=US", ...}`. The
            regex matches "O=Trusted Partners" in the subject. The `x509.isCurrentlyValid`
            attribute reactively monitors certificate validity. Policy permits while the
            certificate is within its validity period.

            For reactive certificate validity monitoring, use the X509 Policy Information
            Point attributes: `<x509.isCurrentlyValid>` and `<x509.isExpired>`.

            ## Certificate Pinning

            Pin specific certificates for critical services:

            ```sapl
            policy "pin payment gateway cert"
            permit
                action == "payment";
                x509.matchesFingerprint(
                    resource.serverCertificate,
                    "a4b2c8d1e5f6789012345678901234567890abcdef1234567890abcdef123456",
                    "SHA-256"
                );
            ```

            Example: `resource.serverCertificate` is the payment gateway's cert.
            `matchesFingerprint` computes SHA-256 of the cert and compares to the
            expected hex fingerprint. Returns true only for exact match.

            ## Limits

            To bound memory and computation on untrusted input, the following limits apply:

            - The certificate input is limited to 256 KB (262144 characters), whether PEM-encoded or Base64 DER.

            These limits apply because this input may originate from the authorization subscription or from policy information points, which are not vetted to the same degree as the policies and variables shipped with the PDP configuration.

            ## Validity Before 1970

            The Java engine and the Rust engine of SAPL differ for a certificate whose notBefore
            or notAfter is before `1970-01-01T00:00:00Z`. The Java engine reads such a certificate.
            In the Rust engine it is an error for every function and attribute of `x509`, because
            the ASN.1 library of that engine counts time from 1970. Policies meant for both
            engines must not rely on such certificates.
            """;

    private static final String RETURNS_TEXT = """
            {
                "type": "string"
            }
            """;

    private static final String RETURNS_BOOLEAN = """
            {
                "type": "boolean"
            }
            """;

    private static final String RETURNS_OBJECT = """
            {
                "type": "object"
            }
            """;

    private static final String RETURNS_ARRAY = """
            {
                "type": "array"
            }
            """;

    static final String ERROR_FAILED_TO_CHECK_DNS_NAME        = "Failed to check DNS name: %s";
    static final String ERROR_FAILED_TO_CHECK_DNS_NAMES       = "Failed to check DNS names: %s";
    static final String ERROR_FAILED_TO_CHECK_IP_ADDRESS      = "Failed to check IP address: %s";
    static final String ERROR_FAILED_TO_CHECK_IP_ADDRESSES    = "Failed to check IP addresses: %s";
    static final String ERROR_FAILED_TO_CHECK_VALIDITY        = "Failed to check validity: %s";
    static final String ERROR_FAILED_TO_ENCODE_CERTIFICATE    = "Failed to encode certificate: %s";
    static final String ERROR_FAILED_TO_EXTRACT_COMMON_NAME   = "Failed to extract common name: %s";
    static final String ERROR_FAILED_TO_EXTRACT_FINGERPRINT   = "Failed to extract fingerprint: %s";
    static final String ERROR_FAILED_TO_EXTRACT_ISSUER_DN     = "Failed to extract issuer DN: %s";
    static final String ERROR_FAILED_TO_EXTRACT_NOT_AFTER     = "Failed to extract notAfter date: %s";
    static final String ERROR_FAILED_TO_EXTRACT_NOT_BEFORE    = "Failed to extract notBefore date: %s";
    static final String ERROR_FAILED_TO_EXTRACT_SANS          = "Failed to extract subject alternative names: %s";
    static final String ERROR_FAILED_TO_EXTRACT_SERIAL_NUMBER = "Failed to extract serial number: %s";
    static final String ERROR_FAILED_TO_EXTRACT_SUBJECT_DN    = "Failed to extract subject DN: %s";
    static final String ERROR_FAILED_TO_MATCH_FINGERPRINT     = "Failed to match fingerprint: %s";
    static final String ERROR_FAILED_TO_PARSE_CERTIFICATE     = "Failed to parse certificate: %s";
    static final String ERROR_HASH_ALGORITHM_UNSUPPORTED      = "Hash algorithm not supported: %s.";
    static final String ERROR_INVALID_ISO8601_FORMAT          = "Invalid ISO 8601 timestamp format: %s.";
    static final String ERROR_INVALID_TIMESTAMP               = "Invalid timestamp: %s";
    static final String ERROR_NO_COMMON_NAME                  = "Certificate subject does not contain a Common Name.";

    private static final String IPV4_OCTET   = "(25[0-5]|2[0-4][0-9]|1[0-9][0-9]|[1-9]?[0-9])";
    private static final Regex  IPV4_LITERAL = LinearRegex
            .compileWholeTextOrRefuse(IPV4_OCTET + "\\." + IPV4_OCTET + "\\." + IPV4_OCTET + "\\." + IPV4_OCTET);

    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;

    private static final int SAN_TYPE_OTHER_NAME    = 0;
    private static final int SAN_TYPE_RFC822_NAME   = 1;
    private static final int SAN_TYPE_DNS_NAME      = 2;
    private static final int SAN_TYPE_X400_ADDRESS  = 3;
    private static final int SAN_TYPE_DIRECTORY     = 4;
    private static final int SAN_TYPE_EDI_PARTY     = 5;
    private static final int SAN_TYPE_URI           = 6;
    private static final int SAN_TYPE_IP_ADDRESS    = 7;
    private static final int SAN_TYPE_REGISTERED_ID = 8;

    @Function(docs = """
            ```parseCertificate(TEXT certPem)```: Parses an X.509 certificate and returns its structure.

            Accepts certificates in PEM or DER format and returns a JSON object containing all
            certificate fields including subject, issuer, validity dates, serial number, and
            public key information. Use this when multiple certificate properties are needed
            in a single policy.
            The Rust engine refuses a certificate whose notBefore or notAfter is before 1970. See the library documentation.

            Example: Validate multiple certificate properties for mTLS
            ```sapl
            policy "require valid partner certificate"
            permit action == "api.call";
              var cert = x509.parseCertificate(subject.clientCertificate);
              cert.subject =~ "O=Trusted Partners Inc";
              cert.issuer =~ "CN=Internal CA";
              cert.serialNumber in resource.allowedSerials;
            ```
            """, schema = RETURNS_OBJECT)
    public static Value parseCertificate(TextValue certificatePem) {
        return withCertificate(certificatePem.value(),
                certificate -> ValueJsonMarshaller.fromJsonNode(buildCertificateObject(certificate)),
                ERROR_FAILED_TO_PARSE_CERTIFICATE);
    }

    @Function(docs = """
            ```extractSubjectDn(TEXT certPem)```: Extracts the Subject Distinguished Name.

            Returns the full DN string in RFC 2253 format. Use this for matching against
            specific organizations or organizational units in certificate-based access control.

            Example: Restrict access to specific department
            ```sapl
            policy "allow hr department only"
            permit action == "read" && resource.type == "personnel-records";
              var subjectDn = x509.extractSubjectDn(subject.clientCertificate);
              subjectDn =~ "OU=Human Resources,O=Acme Corp";
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractSubjectDn(TextValue certificatePem) {
        return withCertificate(certificatePem.value(),
                certificate -> Value.of(certificate.getSubjectX500Principal().getName()),
                ERROR_FAILED_TO_EXTRACT_SUBJECT_DN);
    }

    @Function(docs = """
            ```extractIssuerDn(TEXT certPem)```: Extracts the Issuer Distinguished Name.

            Returns the full issuer DN string in RFC 2253 format. Use this to verify
            certificates were issued by trusted CAs.

            Example: Require certificates from internal CA
            ```sapl
            policy "internal ca only"
            permit
              var issuerDn = x509.extractIssuerDn(subject.clientCertificate);
              issuerDn =~ "CN=Acme Internal CA,O=Acme Corp";
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractIssuerDn(TextValue certificatePem) {
        return withCertificate(certificatePem.value(),
                certificate -> Value.of(certificate.getIssuerX500Principal().getName()),
                ERROR_FAILED_TO_EXTRACT_ISSUER_DN);
    }

    @Function(docs = """
            ```extractCommonName(TEXT certPem)```: Extracts the Common Name from the subject.

            Returns just the CN field from the certificate subject, which typically contains
            the hostname or entity name. If several relative names contain a CN, the most
            specific one is returned, last in encoding order. This is simpler than parsing
            the full DN when only the CN is needed.

            Example: Verify service identity in mTLS
            ```sapl
            policy "service-to-service auth"
            permit action == "invoke";
              var serviceName = x509.extractCommonName(subject.clientCertificate);
              serviceName in resource.allowedServices;
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractCommonName(TextValue certificatePem) {
        return withCertificate(certificatePem.value(), certificate -> {
            val subjectDn  = certificate.getSubjectX500Principal().getName();
            val commonName = extractCnFromDn(subjectDn);
            if (commonName == null) {
                return Value.error(ERROR_NO_COMMON_NAME);
            }
            return Value.of(commonName);
        }, ERROR_FAILED_TO_EXTRACT_COMMON_NAME);
    }

    @Function(docs = """
            ```extractSerialNumber(TEXT certPem)```: Extracts the certificate serial number.

            Returns the serial number as a decimal string. Use this for certificate revocation
            checking or tracking specific certificates in audit logs.

            Example: Block revoked certificates
            ```sapl
            policy "check revocation list"
            deny
              var serial = x509.extractSerialNumber(subject.clientCertificate);
              serial in data.revokedSerials;
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractSerialNumber(TextValue certificatePem) {
        return withCertificate(certificatePem.value(),
                certificate -> Value.of(certificate.getSerialNumber().toString()),
                ERROR_FAILED_TO_EXTRACT_SERIAL_NUMBER);
    }

    @Function(docs = """
            ```extractNotBefore(TEXT certPem)```: Extracts the certificate validity start date.

            Returns the date in ISO 8601 format. Use this to implement time-based access
            restrictions or maintenance windows.
            The Rust engine refuses a certificate whose notBefore or notAfter is before 1970. See the library documentation.

            Example: Enforce staged certificate rollout
            ```sapl
            policy "new certificates only after cutover"
            permit
              var notBefore = x509.extractNotBefore(subject.clientCertificate);
              !time.before(notBefore, "2025-01-01T00:00:00Z");
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractNotBefore(TextValue certificatePem) {
        return withCertificate(certificatePem.value(),
                certificate -> Value.of(certificate.getNotBefore().toInstant().toString()),
                ERROR_FAILED_TO_EXTRACT_NOT_BEFORE);
    }

    @Function(docs = """
            ```extractNotAfter(TEXT certPem)```: Extracts the certificate validity end date.

            Returns the date in ISO 8601 format. Use this to implement proactive certificate
            renewal warnings or temporary access grants.
            The Rust engine refuses a certificate whose notBefore or notAfter is before 1970. See the library documentation.

            Example: Warn about expiring certificates
            ```sapl
            policy "certificate expiring soon"
            permit
              var notAfter = x509.extractNotAfter(subject.clientCertificate);
              time.before(notAfter, time.plusDays(<time.now>, 30));
            advice
              "certificate-renewal-warning"
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractNotAfter(TextValue certificatePem) {
        return withCertificate(certificatePem.value(),
                certificate -> Value.of(certificate.getNotAfter().toInstant().toString()),
                ERROR_FAILED_TO_EXTRACT_NOT_AFTER);
    }

    @Function(docs = """
            ```extractFingerprint(TEXT certPem, TEXT algorithm)```: Computes the certificate fingerprint.

            Computes the hash of the entire certificate using the specified algorithm (SHA-1,
            SHA-256, or SHA-512). Returns the fingerprint as a hexadecimal string. Use this for
            certificate pinning to ensure the exact certificate is being used.

            Example: Certificate pinning for critical services
            ```sapl
            policy "pin database certificate"
            permit action == "query" && resource.type == "production-db";
              var fingerprint = x509.extractFingerprint(subject.clientCertificate, "SHA-256");
              x509.matchesFingerprint(subject.clientCertificate, resource.expectedFingerprint, "SHA-256");
            ```
            """, schema = RETURNS_TEXT)
    public static Value extractFingerprint(TextValue certificatePem, TextValue algorithm) {
        return withCertificate(certificatePem.value(),
                certificate -> computeFingerprint(certificate, algorithm.value()), ERROR_FAILED_TO_EXTRACT_FINGERPRINT);
    }

    @Function(docs = """
            ```matchesFingerprint(TEXT certPem, TEXT expectedFingerprint, TEXT algorithm)```: Checks if certificate matches expected fingerprint.

            Computes the certificate fingerprint using the specified algorithm and compares it
            to the expected value. This implements certificate pinning to ensure the exact
            certificate is being used, preventing man-in-the-middle attacks.
            The expected fingerprint is hexadecimal in either case, with or without a colon
            between the bytes.

            Example: Pin production service certificates
            ```sapl
            policy "verify pinned certificate"
            permit action == "connect" && resource.type == "payment-gateway";
              x509.matchesFingerprint(
                subject.clientCertificate,
                "a1b2c3d4e5f6...",
                "SHA-256"
              );
            ```
            """, schema = RETURNS_BOOLEAN)
    public static Value matchesFingerprint(TextValue certificatePem, TextValue expectedFingerprint,
            TextValue algorithm) {
        return withCertificate(certificatePem.value(), certificate -> {
            val fingerprintResult = computeFingerprint(certificate, algorithm.value());
            if (fingerprintResult instanceof ErrorValue) {
                return fingerprintResult;
            }
            val matches = ((TextValue) fingerprintResult).value()
                    .equalsIgnoreCase(expectedFingerprint.value().replace(":", ""));
            return Value.of(matches);
        }, ERROR_FAILED_TO_MATCH_FINGERPRINT);
    }

    @Function(docs = """
            ```extractSubjectAltNames(TEXT certPem)```: Extracts Subject Alternative Names.

            Returns an array of SANs, which can include DNS names, IP addresses, email addresses,
            and URIs. Each entry is an object with type and value fields. Use this when the
            certificate subject doesn't match the accessed resource name. An IPv4 address is
            written in dotted decimal, an IPv6 address in the compressed lowercase form of RFC 5952.

            Example: Check SAN for virtual hosts
            ```sapl
            policy "allow san-based routing"
            permit action == "route";
              var sans = x509.extractSubjectAltNames(subject.clientCertificate);
              resource.hostname in sans[*].value;
            ```
            """, schema = RETURNS_ARRAY)
    public static Value extractSubjectAltNames(TextValue certificatePem) {
        return withCertificate(certificatePem.value(), certificate -> {
            try {
                val subjectAltNames      = CertificateUtils.extractSubjectAlternativeNames(certificate);
                val subjectAltNamesArray = JSON.arrayNode();

                for (val subjectAltName : subjectAltNames) {
                    val sanObject = JSON.objectNode();
                    sanObject.put("type", getSanTypeName(subjectAltName.type()));
                    sanObject.put("value", subjectAltName.value());
                    subjectAltNamesArray.add(sanObject);
                }

                return ValueJsonMarshaller.fromJsonNode(subjectAltNamesArray);
            } catch (CertificateParsingException exception) {
                return Value.error(ERROR_FAILED_TO_EXTRACT_SANS.formatted(exception.getMessage()));
            }
        }, ERROR_FAILED_TO_EXTRACT_SANS);
    }

    @Function(docs = """
            ```hasDnsName(TEXT certPem, TEXT dnsName)```: Checks if certificate contains a specific DNS name.

            Checks the dNSName Subject Alternative Names for the specified DNS name. The subject
            Common Name is deliberately not consulted, since RFC 9525 deprecates CN-based hostname
            matching. This is simpler than extracting SANs and checking manually, and handles
            wildcard certificates correctly. A wildcard stands for exactly one label at the left
            end. A name with a final dot matches nothing.

            Example: Verify certificate is valid for accessed domain
            ```sapl
            policy "validate domain match"
            permit action == "connect";
              x509.hasDnsName(resource.serverCertificate, resource.domain);
            ```
            """, schema = RETURNS_BOOLEAN)
    public static Value hasDnsName(TextValue certificatePem, TextValue dnsName) {
        return withCertificate(certificatePem.value(), certificate -> {
            val targetDnsName = dnsName.value().toLowerCase(Locale.ROOT);

            try {
                val subjectAltNames = CertificateUtils.extractSubjectAlternativeNames(certificate);
                for (val san : subjectAltNames) {
                    if (san.type() == SAN_TYPE_DNS_NAME && matchesDnsName(san.value(), targetDnsName)) {
                        return Value.of(true);
                    }
                }
            } catch (CertificateParsingException exception) {
                return Value.error(ERROR_FAILED_TO_CHECK_DNS_NAMES.formatted(exception.getMessage()));
            }

            return Value.of(false);
        }, ERROR_FAILED_TO_CHECK_DNS_NAME);
    }

    @Function(docs = """
            ```hasIpAddress(TEXT certPem, TEXT ipAddress)```: Checks if certificate contains a specific IP address.

            Checks Subject Alternative Names for the specified IP address. Use this when
            authorizing connections from IP-identified clients rather than DNS-named hosts.

            Example: Authorize by client IP
            ```sapl
            policy "allow specific ips"
            permit action == "connect";
              x509.hasIpAddress(subject.clientCertificate, environment.sourceIp);
            ```
            """, schema = RETURNS_BOOLEAN)
    public static Value hasIpAddress(TextValue certificatePem, TextValue ipAddress) {
        return withCertificate(certificatePem.value(), certificate -> {
            val targetIp = ipAddress.value();

            try {
                val subjectAltNames = CertificateUtils.extractSubjectAlternativeNames(certificate);
                return Value.of(containsIpAddress(subjectAltNames, targetIp));
            } catch (CertificateParsingException exception) {
                return Value.error(ERROR_FAILED_TO_CHECK_IP_ADDRESSES.formatted(exception.getMessage()));
            }
        }, ERROR_FAILED_TO_CHECK_IP_ADDRESS);
    }

    /**
     * Checks if the given Subject Alternative Names contain a specific IP address.
     *
     * @param subjectAltNames
     * the list of SANs from a certificate
     * @param targetIp
     * the target IP address to search for
     *
     * @return true if the IP address is found in the SANs
     */
    private static boolean containsIpAddress(List<SubjectAlternativeName> subjectAltNames, String targetIp) {
        val targetAddress = parseInetAddress(targetIp);
        if (targetAddress == null) {
            return false;
        }
        for (val san : subjectAltNames) {
            if (san.type() != SAN_TYPE_IP_ADDRESS) {
                continue;
            }
            if (targetAddress.equals(parseInetAddress(san.value()))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Parses a textual IP literal into an InetAddress for normalized comparison.
     * Equivalent textual forms of the same address (for example compressed and
     * expanded IPv6, or differing hex case) yield equal InetAddress instances.
     * Only numeric IP literals are parsed. Hostnames are rejected without any DNS
     * lookup so that attacker-supplied input cannot trigger name resolution.
     *
     * @param ip
     * the textual IP address
     *
     * @return the parsed InetAddress, or null if the text is not a valid IP literal
     */
    private static InetAddress parseInetAddress(String ip) {
        if (!isIpLiteral(ip)) {
            return null;
        }
        try {
            return InetAddress.getByName(ip);
        } catch (UnknownHostException exception) {
            return null;
        }
    }

    /**
     * Determines whether the text is an IP literal rather than a hostname, so that
     * {@link InetAddress#getByName(String)} never performs a DNS lookup. An IPv6
     * literal always contains a colon, which no hostname contains. An IPv4 literal
     * is a dotted decimal quad.
     *
     * @param ip
     * the candidate IP text
     *
     * @return true if the text is an IPv4 or IPv6 literal
     */
    private static boolean isIpLiteral(String ip) {
        // A text the engine cannot search is no literal, so it is never resolved.
        return ip.indexOf(':') >= 0 || (IPV4_LITERAL.isMatch(ip) instanceof IsMatch(var literal) && literal);
    }

    @Function(docs = """
            ```isValidAt(TEXT certPem, TEXT isoTimestamp)```: Checks if certificate is valid at a specific time.

            Returns true if the given timestamp falls within the certificate's validity period
            (between notBefore and notAfter). Use this for time-based access or historical
            audit validation. The timestamp has seconds, an offset, and a year of four digits without a sign.
            A date alone is not accepted.
            The Rust engine refuses a certificate whose notBefore or notAfter is before 1970. See the library documentation.

            Example: Check validity during maintenance window
            ```sapl
            policy "maintenance window access"
            permit action == "admin" && resource.type == "production";
              var maintenanceStart = "2025-06-15T02:00:00Z";
              x509.isValidAt(subject.adminCertificate, maintenanceStart);
            ```
            """, schema = RETURNS_BOOLEAN)
    public static Value isValidAt(TextValue certificatePem, TextValue isoTimestamp) {
        return withCertificate(certificatePem.value(), certificate -> {
            try {
                val timestamp = parseTimestamp(isoTimestamp.value());
                val isValid   = !timestamp.isBefore(certificate.getNotBefore().toInstant())
                        && !timestamp.isAfter(certificate.getNotAfter().toInstant());
                return Value.of(isValid);
            } catch (CryptoException exception) {
                return Value.error(ERROR_INVALID_TIMESTAMP.formatted(exception.getMessage()));
            }
        }, ERROR_FAILED_TO_CHECK_VALIDITY);
    }

    /**
     * Executes an operation on a parsed certificate with automatic error handling.
     * Parses the certificate string and
     * applies the operation, catching any exceptions and converting them to
     * error responses.
     *
     * @param certificateString
     * the certificate string in PEM or DER format
     * @param operation
     * the operation to perform on the certificate
     * @param errorTemplate
     * the template of the error message, which takes the cause
     *
     * @return the result of the operation or an error
     */
    private static Value withCertificate(String certificateString,
            java.util.function.Function<X509Certificate, Value> operation, String errorTemplate) {
        try {
            val certificate = CertificateUtils.parseCertificate(certificateString);
            return operation.apply(certificate);
        } catch (CertificateException | RuntimeException exception) {
            return Value.error(errorTemplate.formatted(exception.getMessage()));
        }
    }

    /**
     * Computes the fingerprint of a certificate using the specified hash algorithm.
     *
     * @param certificate
     * the X509Certificate to fingerprint
     * @param algorithm
     * the hash algorithm name
     *
     * @return a Value containing the hexadecimal fingerprint or an error
     */
    private static Value computeFingerprint(X509Certificate certificate, String algorithm) {
        try {
            val digest           = MessageDigest.getInstance(algorithm);
            val certificateBytes = CertificateUtils.encodeCertificate(certificate);
            val fingerprintBytes = digest.digest(certificateBytes);
            val fingerprintHex   = HexFormat.of().formatHex(fingerprintBytes);
            return Value.of(fingerprintHex);
        } catch (NoSuchAlgorithmException exception) {
            return Value.error(ERROR_HASH_ALGORITHM_UNSUPPORTED.formatted(algorithm));
        } catch (CertificateEncodingException exception) {
            return Value.error(ERROR_FAILED_TO_ENCODE_CERTIFICATE.formatted(exception.getMessage()));
        }
    }

    /**
     * Parses an ISO 8601 timestamp string to an Instant.
     *
     * @param isoTimestamp
     * the ISO 8601 timestamp string
     *
     * @return the parsed Instant
     *
     * @throws CryptoException
     * if the timestamp format is invalid
     */
    private static Instant parseTimestamp(String isoTimestamp) {
        return TimestampReader.read(isoTimestamp)
                .orElseThrow(() -> new CryptoException(ERROR_INVALID_ISO8601_FORMAT.formatted(isoTimestamp)));
    }

    /**
     * Builds a JSON object representation of a certificate with all fields.
     *
     * @param certificate
     * the X509Certificate to represent
     *
     * @return the JSON object containing certificate information
     */
    private static ObjectNode buildCertificateObject(X509Certificate certificate) {
        val certificateObject = JSON.objectNode();

        certificateObject.put("version", certificate.getVersion());
        certificateObject.put("serialNumber", certificate.getSerialNumber().toString());
        certificateObject.put("subject", certificate.getSubjectX500Principal().getName());
        certificateObject.put("issuer", certificate.getIssuerX500Principal().getName());
        certificateObject.put("notBefore", certificate.getNotBefore().toInstant().toString());
        certificateObject.put("notAfter", certificate.getNotAfter().toInstant().toString());
        certificateObject.put("signatureAlgorithm", certificate.getSigAlgName());

        val publicKeyInfo = JSON.objectNode();
        publicKeyInfo.put("algorithm", certificate.getPublicKey().getAlgorithm());
        publicKeyInfo.put("format", certificate.getPublicKey().getFormat());
        certificateObject.set("publicKey", publicKeyInfo);

        return certificateObject;
    }

    /**
     * Extracts the Common Name from a Distinguished Name string. Handles DN strings
     * in RFC 2253 format.
     *
     * @param dn
     * the Distinguished Name string
     *
     * @return the Common Name or null if not present
     */
    private static String extractCnFromDn(String dn) {
        try {
            val ldapName = new LdapName(dn);
            for (val rdn : ldapName.getRdns().reversed()) {
                val commonName = rdn.toAttributes().get("CN");
                if (commonName != null) {
                    return commonName.get().toString();
                }
            }
            return null;
        } catch (NamingException exception) {
            return null;
        }
    }

    /**
     * Checks if a DNS name from a certificate matches a target DNS name. Handles
     * wildcard certificates (e.g.,
     * *.example.com).
     *
     * @param certificateDnsName
     * the DNS name from the certificate (may contain wildcard)
     * @param targetDnsName
     * the target DNS name to match
     *
     * @return true if the names match
     */
    private static boolean matchesDnsName(String certificateDnsName, String targetDnsName) {
        val certName = certificateDnsName.toLowerCase(Locale.ROOT);
        val target   = targetDnsName.toLowerCase(Locale.ROOT);

        // A name with a final dot matches nothing, neither as it is nor under a wildcard.
        if (certName.endsWith(".") || target.endsWith(".")) {
            return false;
        }
        if (certName.equals(target)) {
            return true;
        }

        if (!certName.startsWith("*.")) {
            return false;
        }
        val certBaseDomain = certName.substring(2);
        // RFC 9525: the wildcard occupies only the leftmost label and may not
        // contain an embedded or partial wildcard.
        if (certBaseDomain.contains("*")) {
            return false;
        }
        // RFC 9525: reject wildcards spanning a public suffix or TLD. A safe
        // wildcard base has at least two labels (e.g. *.example.com), never one
        // (e.g. *.com).
        if (certBaseDomain.split("\\.").length < 2) {
            return false;
        }
        // RFC 9525: the wildcard substitutes exactly one leftmost label, so the
        // target must have exactly one more label than the wildcard base.
        val targetParts = target.split("\\.", 2);
        return targetParts.length == 2 && !targetParts[0].isEmpty() && targetParts[1].equals(certBaseDomain);
    }

    /**
     * Converts a Subject Alternative Name type code to its name.
     *
     * @param type
     * the SAN type code
     *
     * @return the corresponding type name
     */
    private static String getSanTypeName(int type) {
        return switch (type) {
        case SAN_TYPE_OTHER_NAME    -> "otherName";
        case SAN_TYPE_RFC822_NAME   -> "rfc822Name";
        case SAN_TYPE_DNS_NAME      -> "dNSName";
        case SAN_TYPE_X400_ADDRESS  -> "x400Address";
        case SAN_TYPE_DIRECTORY     -> "directoryName";
        case SAN_TYPE_EDI_PARTY     -> "ediPartyName";
        case SAN_TYPE_URI           -> "uniformResourceIdentifier";
        case SAN_TYPE_IP_ADDRESS    -> "iPAddress";
        case SAN_TYPE_REGISTERED_ID -> "registeredID";
        default                     -> "unknown";
        };
    }

}
