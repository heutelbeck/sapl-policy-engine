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

import io.sapl.api.pdp.StreamingPolicyDecisionPoint;
import io.sapl.pdp.configuration.PDPConfigurationException;
import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.io.IOCase;
import java.util.TreeSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * PDP configuration source that loads multiple PDP configurations from
 * subdirectories of a root directory.
 * <p>
 * Each subdirectory represents a separate PDP configuration, with the
 * subdirectory name used as the PDP ID. Optionally,
 * root-level files can be loaded as a "default" PDP for backward compatibility.
 * </p>
 * <h2>Directory Layout</h2>
 *
 * <pre>
 * /policies/
 *   pdp.json              (optional: default PDP, if includeRootFiles=true)
 *   main-policy.sapl      (optional: default PDP, if includeRootFiles=true)
 *   production/
 *     pdp.json
 *     strict-access.sapl
 *   staging/
 *     pdp.json
 *     relaxed-access.sapl
 *   development/
 *     permissive.sapl
 * </pre>
 * <p>
 * This source delegates to {@link DirectoryPDPConfigurationSource} for each
 * subdirectory, providing full hot-reload support. When subdirectories are
 * added or removed, corresponding sources are created or closed and
 * {@link ConfigurationEvent.ConfigurationRemoved} is emitted for removed PDPs.
 * </p>
 * <h2>Thread Safety</h2>
 * <p>
 * This class is thread-safe. Child sources are managed in a ConcurrentHashMap,
 * and directory monitoring runs on a background thread.
 * </p>
 *
 * @see DirectoryPDPConfigurationSource
 */
@Slf4j
public final class MultiDirectoryPDPConfigurationSource implements PDPConfigurationSource {

    static final String ERROR_FAILED_TO_CREATE_CHILD_SOURCE = "Failed to create child source for PDP '{}': {}";
    static final String ERROR_FAILED_TO_CREATE_ROOT_SOURCE  = "Failed to create root source for default PDP: {}";
    static final String ERROR_FAILED_TO_LOAD_CONFIGURATIONS = "Failed to load configurations from directory.";
    static final String ERROR_PATH_IS_NOT_DIRECTORY         = "Configuration path is not a directory.";

    static final String WARN_CHILD_SOURCE_CLOSE_FAILED               = "Error closing child source for PDP '{}': {}";
    static final String WARN_DEFAULT_SUBDIRECTORY_SHADOWS_ROOT_FILES = "A subdirectory named 'default' exists. Root files will not be loaded as the default PDP.";
    static final String WARN_DUPLICATE_PDP_ID                        = "Skipping the duplicate PDP ID '{}'.";
    static final String WARN_SUBDIRECTORY_INVALID_NAME               = "Skipping subdirectory with invalid name: {}.";
    static final String WARN_SUBDIRECTORY_WITHOUT_NAME               = "Skipping subdirectory with no name: {}.";
    static final String WARN_SUBSCRIBER_THREW                        = "Configuration subscriber threw on event {}: {}";

    private final Path                                         directoryPath;
    private final boolean                                      includeRootFiles;
    private final DirectoryMonitor                             monitor;
    private final Object                                       childrenLock = new Object();
    private final Map<String, DirectoryPDPConfigurationSource> childSources = new ConcurrentHashMap<>();
    private final SourceSubscriptions                          subscribers  = new SourceSubscriptions();
    private DirectoryPDPConfigurationSource                    rootSource;

    /**
     * Creates a source for the specified root directory, excluding root-level
     * files.
     *
     * @param directoryPath the root directory containing PDP subdirectories
     */
    public MultiDirectoryPDPConfigurationSource(@NonNull Path directoryPath) {
        this(directoryPath, false);
    }

    /**
     * Creates a source with control over root-level file handling.
     *
     * @param directoryPath the root directory containing PDP subdirectories
     * @param includeRootFiles if true, root-level .sapl and pdp.json files
     * are loaded as "default" PDP
     */
    public MultiDirectoryPDPConfigurationSource(@NonNull Path directoryPath, boolean includeRootFiles) {
        this.directoryPath    = PdpIdValidator.resolveHomeFolderIfPresent(directoryPath).toAbsolutePath().normalize();
        this.includeRootFiles = includeRootFiles;
        this.monitor          = new DirectoryMonitor(this.directoryPath, (name, attributes) -> attributes.isDirectory(),
                this::onScan);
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
            closeAllChildSources();
            log.debug("Closed multi-directory configuration source.");
        }
    }

    @Override
    public boolean isClosed() {
        return subscribers.isClosed();
    }

    private void activate() {
        log.info("Loading PDP configurations from multi-directory source: '{}'.", directoryPath);
        validateDirectory();
        monitor.initialize();
        loadInitialSources();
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
                // Isolate a failing subscriber so delivery to others continues.
                log.warn(WARN_SUBSCRIBER_THREW, event, e.getMessage());
            }
        }
    }

    private void validateDirectory() {
        if (!Files.isDirectory(directoryPath)) {
            throw new PDPConfigurationException(ERROR_PATH_IS_NOT_DIRECTORY);
        }
    }

    private void loadInitialSources() {
        try (var stream = Files.list(directoryPath)) {
            val entries = stream.toList();

            for (val entry : entries) {
                if (Files.isDirectory(entry)) {
                    createChildSource(entry);
                }
            }

            if (includeRootFiles) {
                createRootSource();
            }

            log.info("Loaded {} PDP configurations from subdirectories.", childSources.size());
        } catch (Exception e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_LOAD_CONFIGURATIONS, e);
        }
    }

    private void createChildSource(Path subdirectory) {
        val fileNamePath = subdirectory.getFileName();
        if (fileNamePath == null) {
            log.warn(WARN_SUBDIRECTORY_WITHOUT_NAME, subdirectory);
            return;
        }
        val pdpId = fileNamePath.toString();

        if (!PdpIdValidator.isValidPdpId(pdpId)) {
            log.warn(WARN_SUBDIRECTORY_INVALID_NAME, pdpId);
            return;
        }

        if (childSources.containsKey(pdpId)) {
            log.warn(WARN_DUPLICATE_PDP_ID, pdpId);
            return;
        }

        try {
            val holder = new DirectoryPDPConfigurationSource[1];
            val source = new DirectoryPDPConfigurationSource(subdirectory, pdpId,
                    () -> removeChildSourceIfCurrent(pdpId, holder[0]));
            holder[0] = source;
            // Register before subscribing so a removal callback during activation can clean
            // up.
            if (!registerChild(pdpId, source, false)) {
                return;
            }
            try {
                source.subscribe(this::emit);
            } catch (Exception | Error e) {
                childSources.remove(pdpId, source);
                throw e;
            }
            log.debug("Created child source for PDP '{}'.", pdpId);
        } catch (Exception | Error e) {
            log.error(ERROR_FAILED_TO_CREATE_CHILD_SOURCE, pdpId, e.getMessage(), e);
        }
    }

    private void createRootSource() {
        if (childSources.containsKey(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID)) {
            log.warn(WARN_DEFAULT_SUBDIRECTORY_SHADOWS_ROOT_FILES);
            return;
        }

        try {
            val source = new DirectoryPDPConfigurationSource(directoryPath,
                    StreamingPolicyDecisionPoint.DEFAULT_PDP_ID);
            if (!registerChild(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID, source, true)) {
                return;
            }
            try {
                source.subscribe(this::emit);
            } catch (Exception | Error e) {
                childSources.remove(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID, source);
                rootSource = null;
                throw e;
            }
            log.debug("Created root source for default PDP.");
        } catch (Exception | Error e) {
            log.error(ERROR_FAILED_TO_CREATE_ROOT_SOURCE, e.getMessage(), e);
        }
    }

    void removeChildSourceIfCurrent(String pdpId, DirectoryPDPConfigurationSource source) {
        if (childSources.remove(pdpId, source)) {
            source.close();
            emit(new ConfigurationEvent.ConfigurationRemoved(pdpId));
            log.debug("Removed and closed child source for PDP '{}'.", pdpId);
        }
    }

    // Package-private view of the child sources for tests.
    Map<String, DirectoryPDPConfigurationSource> childSources() {
        return childSources;
    }

    private boolean registerChild(String id, DirectoryPDPConfigurationSource source, boolean root) {
        synchronized (childrenLock) {
            if (isClosed()) {
                return false;
            }
            if (root) {
                rootSource = source;
            }
            childSources.put(id, source);
            return true;
        }
    }

    private void closeAllChildSources() {
        final Map<String, DirectoryPDPConfigurationSource> children;
        synchronized (childrenLock) {
            children = Map.copyOf(childSources);
            childSources.clear();
            rootSource = null;
        }
        for (val entry : children.entrySet()) {
            try {
                entry.getValue().close();
            } catch (Exception e) {
                log.warn(WARN_CHILD_SOURCE_CLOSE_FAILED, entry.getKey(), e.getMessage());
            }
        }
    }

    private void onScan(DirectoryMonitor.Listing previous, DirectoryMonitor.Listing current) {
        // The child can observe its own removal between two identical parent listings.
        val names = new TreeSet<String>(IOCase.SYSTEM::checkCompareTo);
        names.addAll(current.entries().keySet());
        names.addAll(childSources.keySet());
        for (val id : names) {
            if (isClosed()) {
                return;
            }
            val source = childSources.get(id);
            if (current.entries().containsKey(id)) {
                if (source == null && (PdpIdValidator.isValidPdpId(id) || previous == null
                        || !previous.entries().containsKey(id))) {
                    createChildSource(directoryPath.resolve(id));
                }
            } else if (source != null && source != rootSource) {
                removeChildSourceIfCurrent(id, source);
            }
        }
    }
}
