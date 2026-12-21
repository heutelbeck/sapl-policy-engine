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
package io.sapl.pdp.configuration;

import static io.sapl.api.semver.Version.tryParse;
import static io.sapl.api.shared.BlankText.isBlank;
import static io.sapl.pdp.SaplBuildInfo.version;
import static java.util.List.copyOf;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;

import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.api.semver.VersionRange;
import io.sapl.compiler.expressions.CompilationContext;
import io.sapl.compiler.expressions.CompilerOptions;
import io.sapl.compiler.expressions.SaplCompilerException;
import io.sapl.compiler.pdp.CompiledPdp;
import io.sapl.compiler.pdp.PdpCompiler;
import io.sapl.compiler.util.CompilationErrorFormatter;
import io.sapl.attributes.repository.AttributeRepositoryRegistry;
import io.sapl.attributes.repository.AttributeRepositoryRegistry.Lookup.None;
import io.sapl.pdp.configuration.PreparationResult.Rejected;
import io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent;
import io.sapl.pdp.plugins.PluginsBundle;
import io.sapl.pdp.plugins.PluginsSource;

import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * Holds the latest compiled PDP configuration per pdpId and notifies
 * registered listeners when the configuration changes.
 * <p>
 * Two event streams drive recompiling: configuration changes from
 * {@link io.sapl.pdp.configuration.source.PDPConfigurationSource} and
 * plugin snapshots from {@link PluginsSource}. Both go through a
 * single {@link ReentrantLock}. Nested callback requests are queued on their
 * requesting thread until the current transition,
 * including its extension commit, completes. No configuration is published until the plugins
 * source has delivered at least one snapshot.
 * <p>
 * Snapshot reads on {@link #getCurrentConfiguration(String)} stay
 * lock-free. The PDP of a pdpId and its status are published as one value.
 */
@Slf4j
public class PdpVoterSource implements AutoCloseable {

    private static final String OPERATION_LOAD_CONFIGURATION = "load configuration '%s' for pdpId '%s'";

    static final String ERROR_CONFIGURATION_ID_BLANK                = "The configuration for pdpId '%s' was rejected because its configuration id is missing or blank.";
    static final String ERROR_CONFIGURATION_REJECTED                = "Configuration '%s' for pdpId '%s' was rejected. %s";
    static final String ERROR_ENGINE_VERSION_INVALID                = "Cannot validate requiredEngineVersion '%s' because the running sapl-pdp build version '%s' is not a valid semantic version. Check the engine build metadata.";
    static final String ERROR_ENGINE_VERSION_MISMATCH               = "The running sapl-pdp version '%s' does not satisfy requiredEngineVersion '%s'. Deploy this configuration on an engine within the required range.";
    static final String ERROR_EXCEPTION_MESSAGE_MISSING             = "No exception message was provided.";
    static final String ERROR_EXTENSIONS_PREPARATION_FAILED         = "Extension preparation failed with %s: %s";
    static final String ERROR_EXTENSIONS_PREPARATION_RESULT_MISSING = "The extension processor for pdpId '%s' returned no preparation result.";
    static final String ERROR_EXTENSION_COMMIT_FAILED               = "Extension commit for configuration '%s' of pdpId '%s' failed with %s";
    static final String ERROR_NO_ATTRIBUTE_REPOSITORIES             = "The configuration names the attribute repository instance %s, but this PDP has no attribute repository instances.";
    static final String ERROR_RECOMPILE_FAILED                      = "Recompilation failed: %s";
    static final String ERROR_UNEXPECTED_CONFIGURATION_FAILURE      = "Configuration update failed with %s";
    static final String WARN_CONFIGURATION_EXPIRED                  = "Configuration expired, failing closed:\n{}";
    static final String WARN_CONFIGURATION_REJECTED                 = "Configuration rejected:\n{}";
    static final String WARN_CONFIGURATION_SOURCE_CLOSED            = "Ignoring {} because the PDP configuration source is closed.";
    static final String WARN_DEFERRED_CONFIGURATION                 = "Configuration for pdpId '{}' arrived before plugins source delivered an initial snapshot. Retained and will compile when plugins are available.";
    static final String WARN_EXTENSION_REMOVAL_FAILED               = "Extension remove for pdpId '{}' failed with {}";
    static final String WARN_LISTENER_FAILED                        = "Update listener for pdpId '{}' failed while processing {} with {}";
    static final String WARN_PLUGIN_UNSUBSCRIBE_FAILED              = "Plugin unsubscribe failed with {}. Closing the remaining PDP resources.";
    static final String WARN_STATUS_TIMESTAMP_UNAVAILABLE           = "Cannot read the status timestamp for pdpId '{}'. Recording the status without a timestamp.";

    private final Clock               clock;
    private final PluginsSource       pluginsSource;
    private final ExtensionsProcessor extensionsProcessor;

    private final @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry;

    private final ReentrantLock            stateLock      = new ReentrantLock();
    private final ConfigurationUpdateQueue updates        = new ConfigurationUpdateQueue(stateLock);
    private final Consumer<PluginsBundle>  pluginListener = this::onPluginsChanged;
    private volatile PluginsBundle         currentPlugins;
    private volatile boolean               closed         = false;

    /**
     * Per-pdpId most recently submitted source configuration. A plugins snapshot
     * recompiles this retained config for the affected pdpId. The served voter
     * remains the last successfully-compiled one until a recompile succeeds.
     * Removed when the configuration source emits a
     * {@link ConfigurationEvent.ConfigurationRemoved}. Mutated only under {@link #stateLock}.
     */
    private final Map<String, RetainedConfiguration> retainedConfigurations = new HashMap<>();

    /**
     * Monotonic plugins-snapshot counter, bumped under {@link #stateLock} on each
     * snapshot. Paired with {@link #servedGeneration} so an incremental migration
     * can skip a pdpId a concurrent config update already brought current.
     */
    private long pluginGeneration = 0;

    /**
     * Per-pdpId plugins generation the served voter was compiled against. Lets the
     * per-pdpId migration triggered by a snapshot skip pdpIds already migrated to
     * (or past) the snapshot's generation. Mutated only under {@link #stateLock}.
     */
    private final Map<String, Long> servedGeneration = new HashMap<>();

    /**
     * Per pdpId, why the configuration source could not deliver a usable
     * configuration. Kept until the source delivers a configuration again, expires
     * or removes the pdpId, so that the PDP stays STALE for as long as it serves a
     * configuration the source no longer confirms. Guarded by {@link #stateLock}.
     */
    private final Map<String, ReportedFailure> sourceFailures = new HashMap<>();

    /**
     * Per pdpId, why the extensions processor could not commit the configuration
     * in effect. Kept until the source delivers the next configuration, expires or
     * removes the pdpId, so that a later plugin change does not make the status
     * look as if the extension data were deployed. Guarded by {@link #stateLock}.
     */
    private final Map<String, ReportedFailure> commitFailures = new HashMap<>();

    /**
     * Per pdpId, the served PDP together with its status. A transition replaces
     * the value as a whole, so a reader never sees the status of one transition
     * with the PDP of another. Written only under {@link #stateLock}, read without
     * a lock.
     */
    private final Map<String, Served> served = new ConcurrentHashMap<>();

    /**
     * Per-PDP update listeners.
     */
    private final Map<String, Set<Consumer<PdpUpdateEvent>>> updateListeners = new ConcurrentHashMap<>();

    /**
     * @param pluginsSource the source of the plugins a configuration is
     * compiled against
     * @param clock the clock of the status timestamps
     * @param attributeRepositoryRegistry the attribute repository instances of
     * the PDP, the ones its attribute broker reads from. {@code null} means
     * the PDP has none, and a configuration that names one is rejected.
     */
    public PdpVoterSource(PluginsSource pluginsSource,
            Clock clock,
            @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry) {
        this(pluginsSource, clock, new EmptyExtensionsProcessor(), attributeRepositoryRegistry);
    }

    /**
     * @param pluginsSource the source of the plugins a configuration is
     * compiled against
     * @param clock the clock of the status timestamps
     * @param extensionsProcessor deploys the extensions of a configuration
     * @param attributeRepositoryRegistry the attribute repository instances of
     * the PDP, the ones its attribute broker reads from. {@code null} means
     * the PDP has none, and a configuration that names one is rejected.
     */
    public PdpVoterSource(PluginsSource pluginsSource,
            Clock clock,
            ExtensionsProcessor extensionsProcessor,
            @Nullable AttributeRepositoryRegistry attributeRepositoryRegistry) {
        this.clock                       = clock;
        this.pluginsSource               = pluginsSource;
        this.extensionsProcessor         = extensionsProcessor;
        this.attributeRepositoryRegistry = attributeRepositoryRegistry;
        try {
            pluginsSource.subscribe(pluginListener);
        } catch (RuntimeException | Error failure) {
            cancelFailedSubscription();
            throw failure;
        }
    }

    private void cancelFailedSubscription() {
        closed = true;
        try {
            pluginsSource.unsubscribe(pluginListener);
        } catch (RuntimeException | Error failure) {
            log.warn(WARN_PLUGIN_UNSUBSCRIBE_FAILED, exceptionDetail(failure), failure);
        }
    }

    /**
     * @return the plugins bundle currently in effect, or {@code null}
     * if the plugins source has not delivered a snapshot yet
     */
    public PluginsBundle getPlugins() {
        return currentPlugins;
    }

    private void onPluginsChanged(PluginsBundle newPlugins) {
        updates.executeSteps(() -> "apply a plugin update", () -> applyPlugins(newPlugins));
    }

    /** Call under {@link #stateLock}. */
    private ConfigurationUpdateQueue.@Nullable Step applyPlugins(PluginsBundle newPlugins) {
        if (ignoreWhenClosed(() -> "apply a plugin update")) {
            return null;
        }
        currentPlugins = newPlugins;
        val targetGeneration = ++pluginGeneration;
        val pdpIds           = new ArrayList<>(retainedConfigurations.keySet());
        return remainingMigrations(pdpIds.iterator(), targetGeneration);
    }

    private ConfigurationUpdateQueue.@Nullable Step remainingMigrations(Iterator<String> pdpIds,
            long targetGeneration) {
        if (!pdpIds.hasNext()) {
            return null;
        }
        val pdpId = pdpIds.next();
        return () -> {
            migratePdpId(pdpId, targetGeneration);
            return remainingMigrations(pdpIds, targetGeneration);
        };
    }

    /** Call under {@link #stateLock}. */
    private void migratePdpId(String pdpId, long targetGeneration) {
        if (closed || servedGeneration.getOrDefault(pdpId, Long.MIN_VALUE) >= targetGeneration) {
            // A concurrent config update already brought this pdpId to the target
            // generation, or the source is closing.
            return;
        }
        val retained = retainedConfigurations.get(pdpId);
        val plugins  = currentPlugins;
        if (retained == null || plugins == null) {
            return;
        }
        loadConfigurationLocked(retained, OnCompileError.FAIL_CLOSED, plugins);
    }

    /**
     * Loads a new configuration for a PDP, compiling all SAPL documents and
     * publishing it to synchronous readers and update listeners.
     * Engine version requirements are checked before extension processing or
     * retaining the configuration. A rejected requirement keeps the last good
     * configuration serving and marks it STALE, or marks the PDP ERROR if none exists.
     * <p>
     * On compilation failure the last successfully compiled voter keeps serving and
     * the PDP transitions to STALE when such a voter exists. Otherwise an error
     * voter is stored and the PDP transitions to ERROR. This method never throws on
     * a compilation failure, so a caller that needs fail-fast behaviour inspects
     * {@link #getPdpStatus(String)} afterwards.
     * <p>
     * If the plugins source has not yet delivered an initial snapshot, the
     * configuration is retained and a warning is logged. It compiles automatically
     * when the plugins source delivers its first snapshot.
     * <p>
     * A load requested while this thread processes another source transition is
     * queued and returns before activation. This includes update listeners,
     * initial subscription delivery and extension callbacks. It runs after the
     * current transition and extension commit. Other threads execute their own
     * loads after acquiring the source lock.
     *
     * @param pdpConfiguration the configuration to load
     */
    public void loadConfiguration(PDPConfiguration pdpConfiguration) {
        updates.execute(() -> OPERATION_LOAD_CONFIGURATION.formatted(pdpConfiguration.configurationId(),
                pdpConfiguration.pdpId()), () -> loadConfigurationNow(pdpConfiguration));
    }

    /** Call under {@link #stateLock}. */
    private void loadConfigurationNow(PDPConfiguration pdpConfiguration) {
        if (ignoreWhenClosed(() -> OPERATION_LOAD_CONFIGURATION.formatted(pdpConfiguration.configurationId(),
                pdpConfiguration.pdpId()))) {
            return;
        }
        val pdpId = pdpConfiguration.pdpId();
        if (pdpConfiguration.configurationId() == null || isBlank(pdpConfiguration.configurationId())) {
            reportConfigurationErrorLocked(pdpId, ERROR_CONFIGURATION_ID_BLANK.formatted(pdpId));
            return;
        }
        val versionError = engineVersionError(version(), pdpConfiguration.requiredEngineVersion());
        if (versionError != null) {
            reportConfigurationErrorLocked(pdpId,
                    ERROR_CONFIGURATION_REJECTED.formatted(pdpConfiguration.configurationId(), pdpId, versionError));
            return;
        }
        // The configuration goes live only if its PDP id may use the attribute repository
        // instance it names. A refusal keeps the last-good configuration and compiles
        // and swaps nothing.
        val refusal = attributeRepositoryRefusal(pdpId, pdpConfiguration);
        if (refusal != null) {
            reportConfigurationErrorLocked(pdpId,
                    ERROR_CONFIGURATION_REJECTED.formatted(pdpConfiguration.configurationId(), pdpId, refusal));
            return;
        }
        // The configuration goes live only if the runtime environment accepts its
        // extension slice. A rejection keeps the last-good configuration and compiles
        // and swaps nothing.
        if (prepareExtensions(pdpId, pdpConfiguration) instanceof Rejected(var reason)) {
            reportConfigurationErrorLocked(pdpId,
                    ERROR_CONFIGURATION_REJECTED.formatted(pdpConfiguration.configurationId(), pdpId, reason));
            return;
        }
        val retained = new RetainedConfiguration(pdpConfiguration, false);
        retainedConfigurations.put(pdpId, retained);
        sourceFailures.remove(pdpId);
        commitFailures.remove(pdpId);
        val plugins = currentPlugins;
        if (plugins == null) {
            replaceStatus(pdpId, new PdpStatus(PdpState.AWAITING_PLUGINS, pdpConfiguration.configurationId(),
                    pdpConfiguration.combiningAlgorithm(), pdpConfiguration.saplDocuments().size(), null, null, null));
            log.warn(WARN_DEFERRED_CONFIGURATION, pdpId);
            return;
        }
        loadConfigurationLocked(retained, OnCompileError.RETAIN_LAST_GOOD, plugins);
    }

    static @Nullable String engineVersionError(String engineVersion, @Nullable String requirement) {
        if (requirement == null) {
            return null;
        }
        val parsedVersion = tryParse(engineVersion);
        if (parsedVersion == null) {
            return ERROR_ENGINE_VERSION_INVALID.formatted(requirement, engineVersion);
        }
        if (!VersionRange.parse(requirement).contains(parsedVersion)) {
            return ERROR_ENGINE_VERSION_MISMATCH.formatted(engineVersion, requirement);
        }
        return null;
    }

    /**
     * How {@link #loadConfigurationLocked} reacts to a compilation failure.
     * {@code RETAIN_LAST_GOOD} is the config-update mode (the runtime is unchanged,
     * so the last-good voter can keep serving). {@code FAIL_CLOSED} is the
     * plugin-swap mode (the runtime changed, so the last-good voter is bound to a
     * retired bundle and cannot be retained). In that mode an unexpected failure,
     * also an {@link Error}, is recorded for the PDP id and not rethrown, so that
     * the other PDP ids still follow the plugin change.
     */
    private enum OnCompileError {
        RETAIN_LAST_GOOD,
        FAIL_CLOSED
    }

    // A pending configuration can reuse the id of the one still serving.
    private record RetainedConfiguration(PDPConfiguration configuration, boolean activated) {}

    private record Served(Optional<CompiledPdp> pdp, PdpStatus status) {

        static final Served NOTHING = new Served(Optional.empty(), PdpStatus.initial());
    }

    private record ReportedFailure(String reason, @Nullable Instant reportedAt) {}

    /** Call under {@link #stateLock}. */
    private void loadConfigurationLocked(RetainedConfiguration retained, OnCompileError onCompileError,
            PluginsBundle plugins) {
        val pdpConfiguration   = retained.configuration();
        val pdpId              = pdpConfiguration.pdpId();
        val previous           = servedFor(pdpId);
        val previousGeneration = servedGeneration.get(pdpId);
        val alreadyServing     = retained.activated() && hasLastGood(previous.status().state());
        try {
            val compiled = compileConfigurationLocked(retained, onCompileError, plugins);
            if (compiled && !alreadyServing) {
                commitExtensions(pdpId, pdpConfiguration);
                retainedConfigurations.put(pdpId, new RetainedConfiguration(pdpConfiguration, true));
            }
        } catch (RuntimeException | Error failure) {
            recordUnexpectedFailure(pdpConfiguration, onCompileError, plugins, previous, previousGeneration, failure);
            if (onCompileError == OnCompileError.RETAIN_LAST_GOOD) {
                throw failure;
            }
        }
    }

    /**
     * Compiles and publishes the configuration. Call under {@link #stateLock}.
     *
     * @return whether the configuration compiled and is served
     */
    private boolean compileConfigurationLocked(RetainedConfiguration retained, OnCompileError onCompileError,
            PluginsBundle plugins) {
        val pdpConfiguration   = retained.configuration();
        val compilationContext = new CompilationContext(pdpConfiguration.pdpId(), pdpConfiguration.configurationId(),
                pdpConfiguration.data(), plugins.functionBroker());
        // As the configuration names it, also if it names none. The attribute broker reads the
        // default instance for an attribute that names none.
        compilationContext.setAttributeRepository(pdpConfiguration.attributeRepository());

        CompiledPdp newConfiguration;
        try {
            compilationContext.setCompilerOptions(CompilerOptions.of(pdpConfiguration.compilerOptions()));
            newConfiguration = PdpCompiler.compilePDPConfiguration(pdpConfiguration, compilationContext, plugins);
        } catch (SaplCompilerException compilerException) {
            handleCompileFailure(pdpConfiguration, onCompileError, plugins, compilerException);
            return false;
        } catch (RuntimeException | StackOverflowError unexpected) {
            // Indexing overflowed the stack, or a compile-time hook (e.g. a plugin function broker invoked during
            // constant
            // folding) violated the never-throw contract. Treat any compile fault as a
            // compile failure so the swap path fails closed rather than stranding a voter
            // bound to the retired bundle.
            handleCompileFailure(pdpConfiguration, onCompileError, plugins, new SaplCompilerException(
                    ERROR_RECOMPILE_FAILED.formatted(exceptionDetail(unexpected)), unexpected));
            return false;
        }

        publishVoter(pdpConfiguration.pdpId(), newConfiguration, servedStatus(retained));
        return true;
    }

    /**
     * The status of a configuration that compiled. It is STALE with the reason of
     * the configuration source for as long as that source cannot deliver a usable
     * configuration for the pdpId. A stale configuration that served before keeps
     * the time of its load, so that its age stays visible. A configuration the
     * source confirms is LOADED and names a failed extension commit for as long as
     * it is in effect. Call under {@link #stateLock}.
     */
    private PdpStatus servedStatus(RetainedConfiguration retained) {
        val configuration = retained.configuration();
        val pdpId         = configuration.pdpId();
        val sourceFailure = sourceFailures.get(pdpId);
        if (sourceFailure == null) {
            val commitFailure = commitFailures.get(pdpId);
            val failedAt      = commitFailure == null ? null : commitFailure.reportedAt();
            val failure       = commitFailure == null ? null : commitFailure.reason();
            return new PdpStatus(PdpState.LOADED, configuration.configurationId(), configuration.combiningAlgorithm(),
                    configuration.saplDocuments().size(), statusTimestamp(pdpId), failedAt, failure);
        }
        val previous = servedFor(pdpId).status().lastSuccessfulLoad();
        val loaded   = retained.activated() ? previous : statusTimestamp(pdpId);
        return new PdpStatus(PdpState.STALE, configuration.configurationId(), configuration.combiningAlgorithm(),
                configuration.saplDocuments().size(), loaded, sourceFailure.reportedAt(), sourceFailure.reason());
    }

    /** Call under {@link #stateLock}. */
    private void recordUnexpectedFailure(PDPConfiguration configuration, OnCompileError onCompileError,
            PluginsBundle plugins, Served previous, @Nullable Long previousGeneration, Throwable failure) {
        val pdpId    = configuration.pdpId();
        val reason   = ERROR_CONFIGURATION_REJECTED.formatted(configuration.configurationId(), pdpId,
                ERROR_UNEXPECTED_CONFIGURATION_FAILURE.formatted(exceptionDetail(failure)));
        val lastGood = previous.pdp().orElse(null);
        val now      = failureTimestamp(pdpId);
        if (failure instanceof RuntimeException && onCompileError == OnCompileError.RETAIN_LAST_GOOD
                && hasLastGood(previous.status().state()) && lastGood != null && lastGood.plugins() == plugins) {
            val voterChanged = getCurrentConfiguration(pdpId).orElse(null) != lastGood;
            served.put(pdpId, new Served(previous.pdp(), stale(previous.status(), now, reason)));
            if (previousGeneration == null) {
                servedGeneration.remove(pdpId);
            } else {
                servedGeneration.put(pdpId, previousGeneration);
            }
            if (voterChanged) {
                notifyListeners(pdpId, new PdpUpdateEvent.Voter(pdpId, lastGood));
            }
        } else {
            val error = new SaplCompilerException(reason, failure);
            publishVoter(pdpId, PdpCompiler.createErrorVoter(configuration, error, plugins),
                    error(previous.status(), now, reason));
        }
        if (failure instanceof Error) {
            log.error("{}", reason, failure);
        } else {
            log.warn("{}", reason, failure);
        }
    }

    private void handleCompileFailure(PDPConfiguration pdpConfiguration, OnCompileError onCompileError,
            PluginsBundle plugins, SaplCompilerException compilerException) {
        val formattedError = ERROR_CONFIGURATION_REJECTED.formatted(pdpConfiguration.configurationId(),
                pdpConfiguration.pdpId(), CompilationErrorFormatter.format(compilerException));
        if (compilerException.getCause() == null) {
            log.warn("{}", formattedError);
        } else {
            log.warn("{}", formattedError, compilerException);
        }
        val pdpId = pdpConfiguration.pdpId();
        val now   = statusTimestamp(pdpId);
        // Keep serving the last-good voter (STALE) only on a config update, where that
        // voter is still bound to the live runtime. A plugin swap (FAIL_CLOSED) must
        // fail closed instead: the last-good voter is bound to the retired bundle.
        val current = servedFor(pdpId);
        if (onCompileError == OnCompileError.RETAIN_LAST_GOOD && hasLastGood(current.status().state())
                && current.pdp().filter(voter -> voter.plugins() == plugins).isPresent()) {
            replaceStatus(pdpId, stale(current.status(), now, formattedError));
        } else {
            val errorVoter = PdpCompiler.createErrorVoter(pdpConfiguration, compilerException, plugins);
            publishVoter(pdpId, errorVoter, error(current.status(), now, formattedError));
        }
    }

    /**
     * Publishes a PDP and its status as one value and tells the update listeners.
     * Call under {@link #stateLock}.
     */
    private void publishVoter(String pdpId, CompiledPdp voter, PdpStatus status) {
        served.put(pdpId, new Served(Optional.of(voter), status));
        servedGeneration.put(pdpId, pluginGeneration);
        notifyListeners(pdpId, new PdpUpdateEvent.Voter(pdpId, voter));
    }

    /**
     * Dispatches a
     * {@link io.sapl.pdp.configuration.source.PDPConfigurationSource.ConfigurationEvent}
     * to the appropriate operation.
     *
     * @param event the configuration event to dispatch
     */
    public void handle(ConfigurationEvent event) {
        switch (event) {
        case ConfigurationEvent.NewConfiguration(var configuration)         -> loadConfiguration(configuration);
        case ConfigurationEvent.ConfigurationRemoved(var pdpId)             -> removeConfigurationForPdp(pdpId);
        case ConfigurationEvent.ConfigurationError(var pdpId, var reason)   -> reportConfigurationError(pdpId, reason);
        case ConfigurationEvent.ConfigurationExpired(var pdpId, var reason) -> expireConfigurationForPdp(pdpId, reason);
        }
    }

    /**
     * Records that a source could not produce a usable configuration for a pdpId.
     * A last-good voter keeps serving and the PDP transitions to STALE. When there
     * is none, the PDP transitions to ERROR and no voter is served, so decisions
     * resolve to the fail-closed no-configuration vote. The served voter is never
     * replaced, since a {@code ConfigurationError} carries no configuration to
     * compile.
     */
    private void reportConfigurationError(String pdpId, String reason) {
        updates.execute(() -> "record a configuration error for pdpId '%s'".formatted(pdpId),
                () -> reportConfigurationErrorNow(pdpId, reason));
    }

    /** Call under {@link #stateLock}. */
    private void reportConfigurationErrorNow(String pdpId, String reason) {
        if (!ignoreWhenClosed(() -> "record a configuration error for pdpId '%s'".formatted(pdpId))) {
            reportConfigurationErrorLocked(pdpId, reason);
        }
    }

    /** Keeps the last-good voter (STALE) or fails closed (ERROR) with a reason. Call under {@link #stateLock}. */
    private void reportConfigurationErrorLocked(String pdpId, String reason) {
        val now = statusTimestamp(pdpId);
        sourceFailures.put(pdpId, new ReportedFailure(reason, now));
        val status = servedFor(pdpId).status();
        if (hasLastGood(status.state())) {
            replaceStatus(pdpId, stale(status, now, reason));
        } else {
            replaceStatus(pdpId, error(status, now, reason));
        }
        log.warn(WARN_CONFIGURATION_REJECTED, reason);
    }

    /**
     * Why the PDP id of a configuration gets no attribute repository instance,
     * or {@code null} if it gets the one it names or, naming none, the default
     * instance.
     */
    private @Nullable String attributeRepositoryRefusal(String pdpId, PDPConfiguration configuration) {
        val named    = configuration.attributeRepository();
        val registry = attributeRepositoryRegistry;
        if (registry == null) {
            return named == null ? null : ERROR_NO_ATTRIBUTE_REPOSITORIES.formatted(named);
        }
        val name = named == null ? registry.defaultRepositoryName() : named;
        return registry.repositoryFor(pdpId, name) instanceof None(var reason) ? reason : null;
    }

    // The extension processor is host code. Its calls are isolated so a throw never
    // crashes the configuration path, a throwing prepare fails closed as a rejection.
    private PreparationResult prepareExtensions(String pdpId, PDPConfiguration configuration) {
        try {
            val result = extensionsProcessor.prepare(pdpId, configuration);
            if (result == null) {
                return new Rejected(ERROR_EXTENSIONS_PREPARATION_RESULT_MISSING.formatted(pdpId));
            }
            return result;
        } catch (RuntimeException | AssertionError e) {
            val exceptionMessage = e.getMessage();
            val message          = exceptionMessage == null || exceptionMessage.isBlank()
                    ? ERROR_EXCEPTION_MESSAGE_MISSING
                    : exceptionMessage;
            val reason           = ERROR_EXTENSIONS_PREPARATION_FAILED.formatted(e.getClass().getSimpleName(), message);
            val formattedError   = ERROR_CONFIGURATION_REJECTED.formatted(configuration.configurationId(), pdpId,
                    reason);
            log.warn("{}", formattedError, e);
            return new Rejected(reason);
        }
    }

    private void commitExtensions(String pdpId, PDPConfiguration configuration) {
        try {
            extensionsProcessor.commit(pdpId, configuration);
        } catch (RuntimeException | AssertionError e) {
            val reason = ERROR_EXTENSION_COMMIT_FAILED.formatted(configuration.configurationId(), pdpId,
                    exceptionDetail(e));
            val now    = statusTimestamp(pdpId);
            commitFailures.put(pdpId, new ReportedFailure(reason, now));
            // An error of the configuration source stays the last error of the status.
            if (!sourceFailures.containsKey(pdpId)) {
                val current = servedFor(pdpId).status();
                replaceStatus(pdpId,
                        new PdpStatus(current.state(), current.configurationId(), current.combiningAlgorithm(),
                                current.documentCount(), current.lastSuccessfulLoad(), now, reason));
            }
            log.warn("{}", reason, e);
        }
    }

    private void removeExtensions(String pdpId) {
        try {
            extensionsProcessor.remove(pdpId);
        } catch (RuntimeException | AssertionError e) {
            log.warn(WARN_EXTENSION_REMOVAL_FAILED, pdpId, exceptionDetail(e), e);
        }
    }

    /**
     * Fails a pdpId closed while keeping it visible. The served voter is dropped so
     * decisions resolve to the fail-closed no-configuration vote, the retained
     * configuration is discarded so a later plugins recompile cannot resurrect the
     * expired configuration, and the PDP transitions to ERROR. A later
     * {@code NewConfiguration} repopulates and re-serves normally.
     */
    private void expireConfigurationForPdp(String pdpId, String reason) {
        updates.execute(() -> "expire the configuration for pdpId '%s'".formatted(pdpId),
                () -> expireConfigurationNow(pdpId, reason));
    }

    /** Call under {@link #stateLock}. */
    private void expireConfigurationNow(String pdpId, String reason) {
        if (ignoreWhenClosed(() -> "expire the configuration for pdpId '%s'".formatted(pdpId))) {
            return;
        }
        val now = statusTimestamp(pdpId);
        retainedConfigurations.remove(pdpId);
        sourceFailures.remove(pdpId);
        commitFailures.remove(pdpId);
        servedGeneration.remove(pdpId);
        served.put(pdpId, new Served(Optional.empty(), error(servedFor(pdpId).status(), now, reason)));
        notifyListeners(pdpId, new PdpUpdateEvent.Removed(pdpId));
        removeExtensions(pdpId);
        log.warn(WARN_CONFIGURATION_EXPIRED, reason);
    }

    private static boolean hasLastGood(PdpState state) {
        return state == PdpState.LOADED || state == PdpState.STALE;
    }

    /** The status of a last-good voter that keeps serving after a failure. */
    private static PdpStatus stale(PdpStatus current, @Nullable Instant now, String reason) {
        return new PdpStatus(PdpState.STALE, current.configurationId(), current.combiningAlgorithm(),
                current.documentCount(), current.lastSuccessfulLoad(), now, reason);
    }

    /** The status of a pdpId that has no servable configuration and fails closed. */
    private static PdpStatus error(PdpStatus current, @Nullable Instant now, String reason) {
        return new PdpStatus(PdpState.ERROR, null, null, 0, current.lastSuccessfulLoad(), now, reason);
    }

    /** What is served for the pdpId. A read creates no entry. */
    private Served servedFor(String pdpId) {
        return served.getOrDefault(pdpId, Served.NOTHING);
    }

    /** Replaces the status and keeps the served PDP. Call under {@link #stateLock}. */
    private void replaceStatus(String pdpId, PdpStatus status) {
        served.put(pdpId, new Served(servedFor(pdpId).pdp(), status));
    }

    private @Nullable Instant statusTimestamp(String pdpId) {
        try {
            return clock.instant();
        } catch (RuntimeException e) {
            log.warn(WARN_STATUS_TIMESTAMP_UNAVAILABLE, pdpId, e);
            return null;
        }
    }

    /** A clock that fails fatally must not keep an unexpected failure from being recorded. */
    private @Nullable Instant failureTimestamp(String pdpId) {
        try {
            return statusTimestamp(pdpId);
        } catch (Error e) {
            log.warn(WARN_STATUS_TIMESTAMP_UNAVAILABLE, pdpId, e);
            return null;
        }
    }

    /**
     * Removes the configuration for a PDP.
     * A removal requested by a callback runs after its current transition.
     *
     * @param pdpId the PDP identifier
     */
    public void removeConfigurationForPdp(String pdpId) {
        updates.execute(() -> "remove the configuration for pdpId '%s'".formatted(pdpId),
                () -> removeConfigurationNow(pdpId));
    }

    /** Call under {@link #stateLock}. */
    private void removeConfigurationNow(String pdpId) {
        if (ignoreWhenClosed(() -> "remove the configuration for pdpId '%s'".formatted(pdpId))) {
            return;
        }
        retainedConfigurations.remove(pdpId);
        sourceFailures.remove(pdpId);
        commitFailures.remove(pdpId);
        servedGeneration.remove(pdpId);
        served.remove(pdpId);
        notifyListeners(pdpId, new PdpUpdateEvent.Removed(pdpId));
        removeExtensions(pdpId);
    }

    /**
     * Returns the current configuration synchronously without taking a lock.
     *
     * @param pdpId the PDP identifier
     * @return the current configuration, or empty if none is loaded
     */
    public Optional<CompiledPdp> getCurrentConfiguration(String pdpId) {
        return servedFor(pdpId).pdp();
    }

    /**
     * Registers a listener that is invoked synchronously whenever the
     * configuration for the given pdpId changes.
     * <p>
     * On subscription the listener is delivered the current state once, under
     * the source lock, so the initial value and any concurrent update arrive in
     * order and no stale configuration can latch downstream. The current state
     * is a {@link PdpUpdateEvent.Voter} when a configuration is loaded, or a
     * {@link PdpUpdateEvent.Removed} when none is. Because the event type has no
     * dedicated "absent" case, {@code Removed} on this initial delivery means
     * "no current configuration" rather than "a configuration was deleted".
     * Both map to a fail-closed no-config decision downstream.
     * Changes requested by the initial callback are queued until it returns.
     *
     * @param pdpId the PDP identifier
     * @param listener the callback to invoke on configuration change
     */
    public void subscribeToUpdates(String pdpId, Consumer<PdpUpdateEvent> listener) {
        if (updates.isProcessingOnCurrentThread()) {
            subscribeNow(pdpId, listener);
        } else {
            updates.execute(() -> "subscribe to updates for pdpId '%s'".formatted(pdpId),
                    () -> subscribeNow(pdpId, listener));
        }
    }

    /** Call under {@link #stateLock}. */
    private void subscribeNow(String pdpId, Consumer<PdpUpdateEvent> listener) {
        if (ignoreWhenClosed(() -> "subscribe to updates for pdpId '%s'".formatted(pdpId))) {
            return;
        }
        updateListeners.computeIfAbsent(pdpId, id -> ConcurrentHashMap.newKeySet()).add(listener);
        // Deliver the current configuration under the lock so a concurrent
        // update cannot interleave between subscription and this initial
        // delivery and leave a stale configuration latched downstream.
        val current = getCurrentConfiguration(pdpId);
        val initial = current.<PdpUpdateEvent>map(voter -> new PdpUpdateEvent.Voter(pdpId, voter))
                .orElseGet(() -> new PdpUpdateEvent.Removed(pdpId));
        notifyListener(listener, pdpId, initial);
    }

    /**
     * Removes a previously registered listener.
     * Unsubscribing after this source closes is a silent, idempotent cleanup.
     *
     * @param pdpId the PDP identifier
     * @param listener the previously registered callback
     */
    public void unsubscribeFromUpdates(String pdpId, Consumer<PdpUpdateEvent> listener) {
        stateLock.lock();
        try {
            val set = updateListeners.get(pdpId);
            if (set != null) {
                set.remove(listener);
                // Prune the entry when the last live subscriber leaves, so
                // transient pdpIds do not leak. Config removal keeps live
                // listeners, so this is the only place that evicts them.
                if (set.isEmpty()) {
                    updateListeners.remove(pdpId);
                }
            }
        } finally {
            stateLock.unlock();
        }
    }

    /**
     * Returns the current status of all known PDPs.
     *
     * @return an unmodifiable map of PDP ID to status
     */
    public Map<String, PdpStatus> getAllPdpStatuses() {
        val result = new HashMap<String, PdpStatus>();
        for (val entry : served.entrySet()) {
            result.put(entry.getKey(), entry.getValue().status());
        }
        return Map.copyOf(result);
    }

    /**
     * Returns the current status of a specific PDP.
     *
     * @param pdpId the PDP identifier
     * @return the current status, or empty if the PDP is unknown
     */
    public Optional<PdpStatus> getPdpStatus(String pdpId) {
        return Optional.ofNullable(served.get(pdpId)).map(Served::status);
    }

    /**
     * Releases all resources.
     * A close requested by a callback runs after its current transition.
     */
    @Override
    public void close() {
        updates.execute(() -> "close the configuration source", this::closeNow);
    }

    /** Call under {@link #stateLock}. */
    private void closeNow() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            try {
                pluginsSource.unsubscribe(pluginListener);
            } catch (RuntimeException | AssertionError failure) {
                log.warn(WARN_PLUGIN_UNSUBSCRIBE_FAILED, exceptionDetail(failure), failure);
            }
            for (val pdpId : retainedConfigurations.keySet()) {
                removeExtensions(pdpId);
            }
        } finally {
            updateListeners.clear();
            served.clear();
            retainedConfigurations.clear();
            sourceFailures.clear();
            commitFailures.clear();
            servedGeneration.clear();
        }
    }

    private void notifyListeners(String pdpId, PdpUpdateEvent event) {
        val set = updateListeners.get(pdpId);
        if (set == null) {
            return;
        }
        for (val listener : copyOf(set)) {
            notifyListener(listener, pdpId, event);
        }
    }

    private void notifyListener(Consumer<PdpUpdateEvent> listener, String pdpId, PdpUpdateEvent event) {
        try {
            listener.accept(event);
        } catch (Exception | AssertionError e) {
            val operation = switch (event) {
            case PdpUpdateEvent.Voter(var ignoredId, var voter) ->
                "configuration '%s'".formatted(voter.metadata().configurationId());
            case PdpUpdateEvent.Removed(var ignoredId)          -> "configuration removal or absence";
            };
            log.warn(WARN_LISTENER_FAILED, pdpId, operation, exceptionDetail(e), e);
        }
    }

    /** Call under {@link #stateLock}. */
    private boolean ignoreWhenClosed(Supplier<String> operation) {
        if (!closed) {
            return false;
        }
        log.warn(WARN_CONFIGURATION_SOURCE_CLOSED, operation.get());
        return true;
    }

    private static String exceptionDetail(Throwable failure) {
        val message = failure.getMessage();
        return failure.getClass().getSimpleName() + ": "
                + (message == null || message.isBlank() ? ERROR_EXCEPTION_MESSAGE_MISSING : message);
    }

}
