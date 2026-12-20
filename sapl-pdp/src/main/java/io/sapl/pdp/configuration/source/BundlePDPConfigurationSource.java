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
package io.sapl.pdp.configuration.source;

import io.sapl.pdp.configuration.PDPConfigurationException;
import io.sapl.pdp.configuration.bundle.BundleParser;
import io.sapl.pdp.configuration.bundle.BundleSecurityPolicy;
import io.sapl.pdp.configuration.bundle.BundleSignatureException;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * PDP configuration source that loads configurations from .saplbundle files in
 * a directory with file watching for hot-reload.
 * <p>
 * Each bundle file represents a single PDP configuration. The PDP ID is derived
 * from the filename (minus the .saplbundle extension). Bundle parsing is
 * delegated to {@link BundleParser}.
 * </p>
 * <h2>Directory Layout</h2>
 *
 * <pre>
 * /bundles/
 *   production.saplbundle     # pdpId = "production"
 *   staging.saplbundle        # pdpId = "staging"
 *   development.saplbundle    # pdpId = "development"
 * </pre>
 *
 * <h2>Publishing Bundles</h2>
 * <p>
 * Publish a bundle atomically: write it to a temporary file and then atomically move
 * or rename it into the watched directory (for example {@link java.nio.file.Files#move}
 * with {@link java.nio.file.StandardCopyOption#ATOMIC_MOVE}). Writing a bundle in place
 * lets the file watcher observe a partial file, which is rejected as a broken bundle
 * and briefly marks the pdpId {@code STALE} until the write completes. An atomic
 * publish is observed as a single complete replacement.
 * </p>
 * <h2>Security Model</h2>
 * <p>
 * This source requires a {@link BundleSecurityPolicy} that determines how
 * bundle signatures are verified.
 * </p>
 * <h2>Thread Safety</h2>
 * <p>
 * This class is thread-safe. The file monitoring thread runs independently and
 * emits events to subscribed listeners.
 * </p>
 *
 * @see BundleParser
 * @see BundleSecurityPolicy
 */
@Slf4j
public final class BundlePDPConfigurationSource implements PDPConfigurationSource {

    private static final String BUNDLE_EXTENSION = ".saplbundle";

    static final String ERROR_FAILED_TO_LOAD_BUNDLE   = "Failed to load bundle '{}': {}";
    static final String ERROR_FAILED_TO_LOAD_BUNDLES  = "Failed to load bundles from directory.";
    static final String ERROR_FAILED_TO_RELOAD_BUNDLE = "Failed to reload bundle: {}.";
    static final String ERROR_PATH_IS_NOT_DIRECTORY   = "Bundle path is not a directory.";
    static final String ERROR_SECURITY_POLICY_NULL    = "Security policy must not be null.";

    static final String WARN_BUNDLE_INVALID_NAME     = "Skipping bundle with invalid name: {}.";
    static final String WARN_BUNDLE_WITHOUT_FILENAME = "Skipping bundle with no filename: {}.";
    static final String WARN_NO_BUNDLES_SIGNED       = """
            No policy bundles found in '{}'. \
            The PDP is running but cannot make authorization decisions. \
            Health status: DOWN. All decisions: INDETERMINATE. \
            To deploy policies, generate a keypair and create a signed bundle: \
            sapl-node bundle keygen -o signing && \
            sapl-node bundle create -i <policy-dir> -o {}/default.saplbundle -k signing.pem \
            Then configure the public key in application.yml: \
            io.sapl.pdp.embedded.bundleSecurity.publicKeyPath=signing.pub""";
    static final String WARN_NO_BUNDLES_UNSIGNED     = """
            No policy bundles found in '{}'. \
            The PDP is running but cannot make authorization decisions. \
            Health status: DOWN. All decisions: INDETERMINATE. \
            To deploy policies, create a bundle: \
            sapl-node bundle create -i <policy-dir> -o {}/default.saplbundle \
            Signature verification is disabled. \
            For production, enable signing with: sapl-node bundle keygen -o signing""";
    static final String WARN_SUBSCRIBER_THREW        = "Configuration subscriber threw on event {}: {}";

    private final Path                 directoryPath;
    private final BundleSecurityPolicy securityPolicy;
    private final DirectoryMonitor     monitor;
    private final SourceSubscriptions  subscribers = new SourceSubscriptions();

    /**
     * Creates a source for the specified bundle directory.
     *
     * @param directoryPath the filesystem directory containing .saplbundle
     * files
     * @param securityPolicy the security policy for bundle signature
     * verification
     * @throws NullPointerException if any parameter is null
     * @throws BundleSignatureException if the security policy is invalid
     */
    public BundlePDPConfigurationSource(@NonNull Path directoryPath, @NonNull BundleSecurityPolicy securityPolicy) {
        Objects.requireNonNull(securityPolicy, ERROR_SECURITY_POLICY_NULL);
        securityPolicy.validate();

        this.directoryPath  = PdpIdValidator.resolveHomeFolderIfPresent(directoryPath).toAbsolutePath().normalize();
        this.securityPolicy = securityPolicy;
        this.monitor        = new DirectoryMonitor(this.directoryPath, this::isBundleFile, this::onScan);
    }

    @Override
    public void subscribe(@NonNull Consumer<ConfigurationEvent> listener) {
        if (subscribers.registerAndClaimActivation(listener)) {
            activate();
        }
    }

    @Override
    public void unsubscribe(@NonNull Consumer<ConfigurationEvent> listener) {
        subscribers.remove(listener);
    }

    @Override
    public void close() {
        if (subscribers.close()) {
            monitor.close();
            log.debug("Closed bundle configuration source.");
        }
    }

    @Override
    public boolean isClosed() {
        return subscribers.isClosed();
    }

    private void activate() {
        log.info("Loading PDP configurations from bundle directory: '{}'.", directoryPath);
        validateDirectory();
        monitor.initialize();
        loadInitialBundles();
        monitor.start();
    }

    private void emit(ConfigurationEvent event) {
        if (subscribers.isClosed()) {
            return;
        }
        for (val subscriber : subscribers) {
            try {
                subscriber.accept(event);
            } catch (Exception | Error e) {
                // Errors as well, an exception to the rule not to mask them: the thread must survive.
                // One misbehaving subscriber must not abort delivery to the
                // others or kill the file-watch thread driving hot reload.
                log.warn(WARN_SUBSCRIBER_THREW, event, e.getMessage());
            }
        }
    }

    private void validateDirectory() {
        if (!Files.isDirectory(directoryPath)) {
            throw new PDPConfigurationException(ERROR_PATH_IS_NOT_DIRECTORY);
        }
    }

    private void loadInitialBundles() {
        try (var stream = Files.list(directoryPath)) {
            val bundles = stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(BUNDLE_EXTENSION)).toList();

            for (val bundlePath : bundles) {
                loadBundle(bundlePath);
            }

            log.info("Loaded {} bundle configurations.", bundles.size());
            if (bundles.isEmpty()) {
                logNoBundlesGuidance();
            }
        } catch (Exception e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_LOAD_BUNDLES, e);
        }
    }

    private void loadBundle(Path bundlePath) {
        val pdpId = derivePdpIdFromBundleName(bundlePath);
        if (pdpId == null) {
            log.warn(WARN_BUNDLE_WITHOUT_FILENAME, bundlePath);
            return;
        }

        if (!PdpIdValidator.isValidPdpId(pdpId)) {
            log.warn(WARN_BUNDLE_INVALID_NAME, bundlePath.getFileName());
            return;
        }

        log.debug("Loading bundle '{}' from: {}.", pdpId, bundlePath);

        try {
            val config = BundleParser.parse(bundlePath, pdpId, securityPolicy);
            emit(new ConfigurationEvent.NewConfiguration(config));
            log.debug("Loaded bundle '{}' with {} SAPL documents.", pdpId, config.saplDocuments().size());
        } catch (Exception | Error e) {
            // A present bundle that is definitively broken (bad signature, malformed).
            log.error(ERROR_FAILED_TO_LOAD_BUNDLE, pdpId, e.getMessage(), e);
            emit(new ConfigurationEvent.ConfigurationError(pdpId,
                    e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    private String derivePdpIdFromBundleName(Path bundlePath) {
        val fileNamePath = bundlePath.getFileName();
        if (fileNamePath == null) {
            return null;
        }
        val fileName = fileNamePath.toString();
        return fileName.substring(0, fileName.length() - BUNDLE_EXTENSION.length());
    }

    private void logNoBundlesGuidance() {
        if (securityPolicy.signatureRequired()) {
            log.warn(WARN_NO_BUNDLES_SIGNED, directoryPath, directoryPath);
        } else {
            log.warn(WARN_NO_BUNDLES_UNSIGNED, directoryPath, directoryPath);
        }
    }

    private boolean isBundleFile(Path file, BasicFileAttributes attributes) {
        return attributes.isRegularFile() && file.getFileName().toString().endsWith(BUNDLE_EXTENSION);
    }

    private void onScan(DirectoryMonitor.Listing previous, DirectoryMonitor.Listing current) {
        if (previous != null) {
            current.forEachChange(previous, this::bundleChanged);
        }
    }

    private void bundleChanged(String name, boolean present) {
        if (isClosed()) {
            return;
        }
        val path = directoryPath.resolve(name);
        if (present) {
            try {
                loadBundle(path);
            } catch (Exception | Error e) {
                log.error(ERROR_FAILED_TO_RELOAD_BUNDLE, name, e);
            }
        } else {
            val pdpId = derivePdpIdFromBundleName(path);
            if (PdpIdValidator.isValidPdpId(pdpId)) {
                emit(new ConfigurationEvent.ConfigurationRemoved(pdpId));
                log.info("Removed configuration for deleted bundle '{}'.", pdpId);
            }
        }
    }
}
