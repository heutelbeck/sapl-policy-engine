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
import org.apache.commons.io.monitor.FileAlterationListenerAdaptor;
import org.apache.commons.io.monitor.FileAlterationMonitor;
import org.apache.commons.io.monitor.FileAlterationObserver;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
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

    private static final long POLL_INTERVAL_MS        = 500;
    private static final long MONITOR_STOP_TIMEOUT_MS = 5000;

    static final String ERROR_FAILED_TO_CREATE_CHILD_SOURCE          = "Failed to create child source for PDP '{}': {}";
    static final String ERROR_FAILED_TO_CREATE_ROOT_SOURCE           = "Failed to create root source for default PDP: {}";
    static final String ERROR_FAILED_TO_FORCE_STOP_DIRECTORY_MONITOR = "Failed to force stop directory monitor.";
    static final String ERROR_FAILED_TO_LOAD_CONFIGURATIONS          = "Failed to load configurations from directory.";
    static final String ERROR_FAILED_TO_START_MONITOR                = "Failed to start directory monitor.";
    static final String ERROR_PATH_IS_NOT_DIRECTORY                  = "Configuration path is not a directory.";

    static final String WARN_CHILD_SOURCE_CLOSE_FAILED               = "Error closing child source for PDP '{}': {}";
    static final String WARN_DEFAULT_SUBDIRECTORY_SHADOWS_ROOT_FILES = "A subdirectory named 'default' exists. Root files will not be loaded as the default PDP.";
    static final String WARN_DIRECTORY_MONITOR_STOP_FAILED           = "Error stopping directory monitor.";
    static final String WARN_DUPLICATE_PDP_ID                        = "Skipping the duplicate PDP ID '{}'.";
    static final String WARN_SUBDIRECTORY_INVALID_NAME               = "Skipping subdirectory with invalid name: {}.";
    static final String WARN_SUBDIRECTORY_WITHOUT_NAME               = "Skipping subdirectory with no name: {}.";
    static final String WARN_SUBSCRIBER_THREW                        = "Configuration subscriber threw on event {}: {}";

    private final Path                                         directoryPath;
    private final boolean                                      includeRootFiles;
    private final FileAlterationMonitor                        monitor;
    private final Map<String, DirectoryPDPConfigurationSource> childSources = new ConcurrentHashMap<>();
    private final Set<Consumer<ConfigurationEvent>>            subscribers  = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean                                activated    = new AtomicBoolean(false);
    private final AtomicBoolean                                closed       = new AtomicBoolean(false);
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
        this.monitor          = new FileAlterationMonitor(POLL_INTERVAL_MS);
    }

    @Override
    public void subscribe(@NonNull Consumer<ConfigurationEvent> listener) {
        if (closed.get()) {
            return;
        }
        subscribers.add(listener);
        if (activated.compareAndSet(false, true)) {
            activate();
        }
    }

    @Override
    public void unsubscribe(@NonNull Consumer<ConfigurationEvent> listener) {
        subscribers.remove(listener);
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            stopMonitorSafely();
            closeAllChildSources();
            subscribers.clear();
            log.debug("Closed multi-directory configuration source.");
        }
    }

    @Override
    public boolean isClosed() {
        return closed.get();
    }

    private void activate() {
        log.info("Loading PDP configurations from multi-directory source: '{}'.", directoryPath);
        validateDirectory();
        val observer = observer();
        loadInitialSources();
        startDirectoryMonitor(observer);
    }

    private void emit(ConfigurationEvent event) {
        if (closed.get()) {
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
            childSources.put(pdpId, source);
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
            source.subscribe(this::emit);
            rootSource = source;
            childSources.put(StreamingPolicyDecisionPoint.DEFAULT_PDP_ID, source);
            log.debug("Created root source for default PDP.");
        } catch (Exception | Error e) {
            log.error(ERROR_FAILED_TO_CREATE_ROOT_SOURCE, e.getMessage(), e);
        }
    }

    private FileAlterationObserver observer() {
        try {
            return DirectoryObservers.observe(directoryPath,
                    file -> directoryPath.equals(file.toPath().getParent()) && file.isDirectory(),
                    new SubdirectoryChangeListener());
        } catch (Exception e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_START_MONITOR, e);
        }
    }

    private void startDirectoryMonitor(FileAlterationObserver observer) {
        try {
            DirectoryObservers.start(monitor, observer);
            log.debug("Started directory monitoring on: {}.", directoryPath);
        } catch (Exception e) {
            throw new PDPConfigurationException(ERROR_FAILED_TO_START_MONITOR, e);
        }
    }

    private void stopMonitorSafely() {
        try {
            monitor.stop(MONITOR_STOP_TIMEOUT_MS);
        } catch (Exception e) {
            log.warn(WARN_DIRECTORY_MONITOR_STOP_FAILED, e);
            try {
                monitor.stop(0);
            } catch (Exception e2) {
                log.error(ERROR_FAILED_TO_FORCE_STOP_DIRECTORY_MONITOR, e2);
            }
        }
    }

    // A child's own deferred removal (its directory vanished) must drop only that
    // instance, never a live replacement re-registered under the same pdpId.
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

    private void closeAllChildSources() {
        for (val entry : childSources.entrySet()) {
            try {
                entry.getValue().close();
            } catch (Exception e) {
                log.warn(WARN_CHILD_SOURCE_CLOSE_FAILED, entry.getKey(), e.getMessage());
            }
        }
        childSources.clear();
        rootSource = null;
    }

    /**
     * Listener for subdirectory additions and removals.
     */
    private class SubdirectoryChangeListener extends FileAlterationListenerAdaptor {

        @Override
        public void onDirectoryCreate(File directory) {
            if (closed.get()) {
                return;
            }
            val path = directory.toPath();
            log.debug("Detected new subdirectory: {}.", directory.getName());
            createChildSource(path);
        }

        @Override
        public void onDirectoryDelete(File directory) {
            if (closed.get()) {
                return;
            }
            val pdpId = directory.getName();
            log.debug("Detected subdirectory removal: {}.", pdpId);
            val source = childSources.get(pdpId);
            if (source != null && source != rootSource) {
                removeChildSourceIfCurrent(pdpId, source);
            }
        }
    }

}
