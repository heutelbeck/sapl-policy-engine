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

import io.sapl.api.pdp.configuration.CombiningAlgorithm;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.DefaultDecision;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.ErrorHandling;
import io.sapl.api.pdp.configuration.CombiningAlgorithm.VotingMode;
import io.sapl.api.pdp.configuration.PDPConfiguration;
import io.sapl.pdp.configuration.PDPConfigurationException;
import lombok.val;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.abort;

@DisplayName("MultiDirectoryPDPConfigurationSource")
class MultiDirectoryPDPConfigurationSourceTests {

    private static final CombiningAlgorithm DENY_OVERRIDES     = new CombiningAlgorithm(VotingMode.PRIORITY_DENY,
            DefaultDecision.DENY, ErrorHandling.PROPAGATE);
    private static final CombiningAlgorithm PERMIT_OVERRIDES   = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT,
            DefaultDecision.PERMIT, ErrorHandling.PROPAGATE);
    private static final CombiningAlgorithm DENY_UNLESS_PERMIT = new CombiningAlgorithm(VotingMode.PRIORITY_PERMIT,
            DefaultDecision.DENY, ErrorHandling.ABSTAIN);

    @TempDir
    Path tempDir;

    private MultiDirectoryPDPConfigurationSource source;

    @AfterEach
    void tearDown() {
        if (source != null) {
            source.close();
        }
    }

    private List<PDPConfiguration> captureConfigurations(PDPConfigurationSource src) {
        val capture = new CapturingSubscriber();
        src.subscribe(capture);
        return capture.configs();
    }

    @Test
    @DisplayName("a stale child's deferred removal does not evict a live replacement re-registered under the same pdpId")
    void whenStaleChildRemovalFiresThenLiveReplacementUnderSamePdpIdSurvives() throws IOException {
        val staleDir = Files.createDirectories(tempDir.resolve("stale-instance"));
        val liveDir  = Files.createDirectories(tempDir.resolve("live-instance"));
        val stale    = new DirectoryPDPConfigurationSource(staleDir, "production", () -> {});
        val live     = new DirectoryPDPConfigurationSource(liveDir, "production", () -> {});
        source = new MultiDirectoryPDPConfigurationSource(tempDir);
        source.childSources().put("production", live);

        source.removeChildSourceIfCurrent("production", stale);

        assertThat(source.childSources()).containsEntry("production", live);
        stale.close();
    }

    @Test
    @DisplayName("when loading from subdirectories then voter source receives config for each")
    void whenLoadingFromSubdirectoriesThenVoterSourceReceivesConfigForEach() throws IOException {
        createSubdirectoryWithPolicy("arkham", DENY_OVERRIDES, "forbidden.sapl",
                "policy \"forbidden\" deny subject.sanity < 50;");
        createSubdirectoryWithPolicy("innsmouth", PERMIT_OVERRIDES, "access.sapl",
                "policy \"access\" permit subject.species == \"deep_one\";");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(2);

        val pdpIds = configs.stream().map(PDPConfiguration::pdpId).toList();
        assertThat(pdpIds).containsExactlyInAnyOrder("arkham", "innsmouth");

        val arkhamConfig = configs.stream().filter(c -> "arkham".equals(c.pdpId())).findFirst().orElseThrow();
        assertThat(arkhamConfig.combiningAlgorithm()).isEqualTo(DENY_OVERRIDES);
        assertThat(arkhamConfig.saplDocuments()).hasSize(1);

        val innsmouthConfig = configs.stream().filter(c -> "innsmouth".equals(c.pdpId())).findFirst().orElseThrow();
        assertThat(innsmouthConfig.combiningAlgorithm()).isEqualTo(PERMIT_OVERRIDES);
    }

    @Test
    @DisplayName("when include root files is true then root files are loaded as default pdp")
    void whenIncludeRootFilesIsTrueThenRootFilesAreLoadedAsDefaultPdp() throws IOException {
        createFile(tempDir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "DENY", "errorHandling": "ABSTAIN" } }
                        """);
        createFile(tempDir.resolve("root-policy.sapl"), "policy \"root\" permit true;");
        createSubdirectoryWithPolicy("tenant-a", PERMIT_OVERRIDES, "tenant.sapl", "policy \"tenant\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir, true);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(2);

        val pdpIds = configs.stream().map(PDPConfiguration::pdpId).toList();
        assertThat(pdpIds).containsExactlyInAnyOrder("default", "tenant-a");

        val defaultConfig = configs.stream().filter(c -> "default".equals(c.pdpId())).findFirst().orElseThrow();
        assertThat(defaultConfig.combiningAlgorithm()).isEqualTo(DENY_UNLESS_PERMIT);
    }

    @Test
    @DisplayName("deleting an ignored default subdirectory keeps the root configuration active")
    void whenLateDefaultSubdirectoryIsDeletedThenRootConfigurationRemains() throws IOException {
        writePdpJson(tempDir);
        source = new MultiDirectoryPDPConfigurationSource(tempDir, true);
        val capture = new CapturingSubscriber();
        source.subscribe(capture);
        val root = source.childSources().get("default");
        assertThat(capture.configs()).extracting(PDPConfiguration::pdpId).containsExactly("default");

        // The monitor processes siblings in name order.
        val duplicate = Files.createDirectory(tempDir.resolve("default"));
        Files.createDirectory(tempDir.resolve("tenant-a"));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(
                () -> assertThat(capture.configs()).extracting(PDPConfiguration::pdpId).contains("tenant-a"));
        Files.delete(duplicate);
        Files.createDirectory(tempDir.resolve("tenant-b"));
        await().atMost(Duration.ofSeconds(5)).untilAsserted(
                () -> assertThat(capture.configs()).extracting(PDPConfiguration::pdpId).contains("tenant-b"));

        assertThat(capture.removedPdpIds()).isEmpty();
        assertThat(source.childSources()).containsEntry("default", root);
        assertThat(root.isClosed()).isFalse();
    }

    @Test
    @DisplayName("when include root files is false then root files are ignored")
    void whenIncludeRootFilesIsFalseThenRootFilesAreIgnored() throws IOException {
        createFile(tempDir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" } }
                        """);
        createFile(tempDir.resolve("root-policy.sapl"), "policy \"root\" permit true;");
        createSubdirectoryWithPolicy("tenant-a", PERMIT_OVERRIDES, "tenant.sapl", "policy \"tenant\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir, false);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("tenant-a");
    }

    @Test
    @DisplayName("when subdirectory named default exists then root files not loaded as default")
    void whenSubdirectoryNamedDefaultExistsThenRootFilesNotLoadedAsDefault() throws IOException {
        createSubdirectoryWithPolicy("default", PERMIT_OVERRIDES, "default.sapl", "policy \"default-dir\" deny true;");
        createFile(tempDir.resolve("root-policy.sapl"), "policy \"root\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir, true);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("default");
        assertThat(configs.getFirst().combiningAlgorithm()).isEqualTo(PERMIT_OVERRIDES);
    }

    @Test
    @DisplayName("when directory does not exist then subscribe throws exception")
    void whenDirectoryDoesNotExistThenSubscribeThrowsException() {
        val nonExistentPath = tempDir.resolve("non-existent");
        source = new MultiDirectoryPDPConfigurationSource(nonExistentPath);

        val capture = new CapturingSubscriber();

        assertThatThrownBy(() -> source.subscribe(capture)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(MultiDirectoryPDPConfigurationSource.ERROR_PATH_IS_NOT_DIRECTORY);
    }

    @Test
    @DisplayName("when path is not a directory then subscribe throws exception")
    void whenPathIsNotADirectoryThenSubscribeThrowsException() throws IOException {
        val file = tempDir.resolve("not-a-directory.txt");
        createFile(file, "content");
        source = new MultiDirectoryPDPConfigurationSource(file);

        val capture = new CapturingSubscriber();

        assertThatThrownBy(() -> source.subscribe(capture)).isInstanceOf(PDPConfigurationException.class)
                .hasMessage(MultiDirectoryPDPConfigurationSource.ERROR_PATH_IS_NOT_DIRECTORY);
    }

    @Test
    @DisplayName("when empty directory then voter source not invoked")
    void whenEmptyDirectoryThenVoterSourceNotInvoked() {
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        assertThat(captureConfigurations(source)).isEmpty();
    }

    @Test
    @DisplayName("when subdirectory has invalid name then it is skipped")
    void whenSubdirectoryHasInvalidNameThenItIsSkipped() throws IOException {
        createSubdirectoryWithPolicy("valid-name", DENY_OVERRIDES, "policy.sapl", "policy \"test\" permit true;");
        val invalidDir = tempDir.resolve("invalid name with spaces");
        Files.createDirectory(invalidDir);
        createFile(invalidDir.resolve("policy.sapl"), "policy \"invalid\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("valid-name");
    }

    @Test
    @DisplayName("when subdirectory is added then new source is created")
    void whenSubdirectoryIsAddedThenNewSourceIsCreated() throws IOException {
        createSubdirectoryWithPolicy("initial", DENY_OVERRIDES, "policy.sapl", "policy \"initial\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);

        createSubdirectoryWithPolicy("added", PERMIT_OVERRIDES, "policy.sapl", "policy \"added\" deny true;");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(configs).hasSizeGreaterThanOrEqualTo(2);
            val pdpIds = configs.stream().map(PDPConfiguration::pdpId).toList();
            assertThat(pdpIds).contains("added");
        });
    }

    @Test
    @DisplayName("when subdirectory is removed then source is disposed")
    void whenSubdirectoryIsRemovedThenSourceIsDisposed() throws IOException {
        val keepDir = tempDir.resolve("keep");
        Files.createDirectory(keepDir);
        writePdpJson(keepDir);
        createFile(keepDir.resolve("policy.sapl"), "policy \"keep\" permit true;");

        val removableDir = tempDir.resolve("removable");
        Files.createDirectory(removableDir);
        writePdpJson(removableDir);
        createFile(removableDir.resolve("policy.sapl"), "policy \"removable\" deny true;");

        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val capture = new CapturingSubscriber();
        source.subscribe(capture);

        assertThat(capture.configs()).hasSize(2);
        val initialPdpIds = capture.configs().stream().map(PDPConfiguration::pdpId).toList();
        assertThat(initialPdpIds).containsExactlyInAnyOrder("keep", "removable");

        // Delete the removable directory
        deleteDirectory(removableDir);

        // Wait for file watcher to detect removal and verify configuration is removed
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(capture.removedPdpIds()).contains("removable"));
    }

    @Test
    @DisplayName("a subdirectory that appears between the first load and the start of the monitoring is loaded")
    void whenSubdirectoryAppearsRightAfterFirstLoadThenItIsLoaded() throws IOException {
        createSubdirectoryWithPolicy("initial", DENY_OVERRIDES, "policy.sapl", "policy \"initial\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);
        val capture = new CapturingSubscriber();
        val first   = new AtomicBoolean(true);

        source.subscribe(event -> {
            capture.accept(event);
            if (first.getAndSet(false)) {
                ThrowingSubscriber.unchecked(() -> createSubdirectoryWithPolicy("added", PERMIT_OVERRIDES,
                        "policy.sapl", "policy \"added\" deny true;"));
            }
        });

        await().atMost(Duration.ofSeconds(5)).untilAsserted(
                () -> assertThat(capture.configs()).extracting(PDPConfiguration::pdpId).contains("added"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("io.sapl.pdp.configuration.source.ThrowingSubscriber#all")
    @DisplayName("a subscriber that throws does not stop reloads for the others")
    void whenOneSubscriberThrowsThenOthersStillReceiveReloads(ThrowingSubscriber hostile) throws IOException {
        createSubdirectoryWithPolicy("initial", DENY_OVERRIDES, "policy.sapl", "policy \"initial\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val recorder = new CapturingSubscriber();
        source.subscribe(recorder);
        // A throwing subscriber must not starve the others.
        source.subscribe(hostile);

        for (val added : List.of("added", "later")) {
            createSubdirectoryWithPolicy(added, PERMIT_OVERRIDES, "policy.sapl", "policy \"added\" deny true;");

            await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
                val pdpIds = recorder.configs().stream().map(PDPConfiguration::pdpId).toList();
                assertThat(pdpIds).contains(added);
            });
        }
    }

    @Test
    @DisplayName("when child is added then removed then removal event is propagated")
    void whenChildIsAddedThenRemovedThenRemovalEventIsPropagated() throws IOException {
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val recorder = new CapturingSubscriber();
        source.subscribe(recorder);

        val transientDir = tempDir.resolve("transient");
        Files.createDirectory(transientDir);
        writePdpJson(transientDir);
        createFile(transientDir.resolve("policy.sapl"), "policy \"transient\" permit true;");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            val pdpIds = recorder.configs().stream().map(PDPConfiguration::pdpId).toList();
            assertThat(pdpIds).contains("transient");
        });

        deleteDirectory(transientDir);

        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(recorder.removedPdpIds()).contains("transient"));
    }

    @Test
    @DisplayName("when file in subdirectory changes then voter source receives updated config")
    void whenFileInSubdirectoryChangesThenVoterSourceReceivesUpdatedConfig() throws IOException {
        val subdirPath = createSubdirectoryWithPolicy("mutable", DENY_OVERRIDES, "policy.sapl",
                "policy \"original\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);

        createFile(subdirPath.resolve("policy.sapl"), "policy \"modified\" deny true;");

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(configs.size()).isGreaterThanOrEqualTo(2);
            assertThat(configs.getLast().saplDocuments().getFirst()).contains("modified");
        });
    }

    @Test
    @DisplayName("when loading child directory then content derived id is assigned")
    void whenLoadingChildDirectoryThenContentDerivedIdIsAssigned() throws IOException {
        createSubdirectoryWithPolicy("cultist", DENY_OVERRIDES, "ritual.sapl", "policy \"ritual\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir, false);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().configurationId()).matches("^dir:cultist@[0-9a-f]{16}$");
    }

    @Test
    @DisplayName("when dispose is called then is disposed returns true")
    void whenDisposeIsCalledThenIsDisposedReturnsTrue() throws IOException {
        createSubdirectoryWithPolicy("disposable", DENY_OVERRIDES, "policy.sapl", "policy \"test\" permit true;");

        source = new MultiDirectoryPDPConfigurationSource(tempDir);
        captureConfigurations(source);

        assertThat(source.isClosed()).isFalse();

        source.close();

        assertThat(source.isClosed()).isTrue();
    }

    @Test
    @DisplayName("when dispose is called twice then is idempotent")
    void whenDisposeIsCalledTwiceThenIsIdempotent() throws IOException {
        createSubdirectoryWithPolicy("disposable", DENY_OVERRIDES, "policy.sapl", "policy \"test\" permit true;");

        source = new MultiDirectoryPDPConfigurationSource(tempDir);
        captureConfigurations(source);

        source.close();
        source.close();

        assertThat(source.isClosed()).isTrue();
    }

    @Test
    @DisplayName("when symlink subdirectory present then it is loaded")
    void whenSymlinkSubdirectoryPresentThenItIsLoaded(@TempDir Path externalDir) throws IOException {
        createSubdirectoryWithPolicy("real", DENY_OVERRIDES, "policy.sapl", "policy \"real\" permit true;");

        // Create target directory OUTSIDE the watched directory
        val target = externalDir.resolve("target");
        Files.createDirectory(target);
        writePdpJson(target);
        createFile(target.resolve("policy.sapl"), "policy \"target\" deny true;");

        val link = tempDir.resolve("link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            abort("Symlinks not supported on this platform: " + e.getMessage());
        }
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        // Symlinks are followed for flexible deployment scenarios
        assertThat(configs).hasSize(2);
        val pdpIds = configs.stream().map(PDPConfiguration::pdpId).toList();
        assertThat(pdpIds).containsExactlyInAnyOrder("real", "link");
    }

    @Test
    @DisplayName("when symlink directory provided then it is accepted")
    void whenSymlinkDirectoryProvidedThenItIsAccepted() throws IOException {
        val realDir = tempDir.resolve("real");
        Files.createDirectory(realDir);
        val tenantDir = realDir.resolve("tenant");
        Files.createDirectory(tenantDir);
        createFile(tenantDir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" } }
                        """);
        createFile(tenantDir.resolve("policy.sapl"), "policy \"test\" permit true;");

        val linkDir = tempDir.resolve("link");
        try {
            Files.createSymbolicLink(linkDir, realDir);
        } catch (IOException | UnsupportedOperationException e) {
            abort("Symlinks not supported on this platform: " + e.getMessage());
        }
        // Symlink directories are accepted for flexible deployment scenarios
        source = new MultiDirectoryPDPConfigurationSource(linkDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
    }

    @Test
    @DisplayName("when symlink subdirectory added after start then it is loaded")
    void whenSymlinkSubdirectoryAddedAfterStartThenItIsLoaded(@TempDir Path externalDir) throws IOException {
        createSubdirectoryWithPolicy("initial", DENY_OVERRIDES, "policy.sapl", "policy \"initial\" permit true;");

        // Create target directory OUTSIDE the watched directory
        val target = externalDir.resolve("symlink-target");
        Files.createDirectory(target);
        writePdpJson(target);
        createFile(target.resolve("policy.sapl"), "policy \"target\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("initial");

        // Add a symlink subdirectory pointing to the external target
        val link = tempDir.resolve("link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            abort("Symlinks not supported on this platform: " + e.getMessage());
        }

        // Wait for file watcher to pick up the symlink. It should be loaded.
        await().atMost(Duration.ofSeconds(5)).pollDelay(Duration.ofMillis(600)).untilAsserted(() -> {
            val pdpIds = configs.stream().map(PDPConfiguration::pdpId).distinct().toList();
            assertThat(pdpIds).contains("link");
        });
    }

    @Test
    @DisplayName("when many subdirectories then all are loaded")
    void whenManySubdirectoriesThenAllAreLoaded() throws IOException {
        for (int i = 0; i < 10; i++) {
            createSubdirectoryWithPolicy("tenant-" + i, DENY_OVERRIDES, "policy.sapl",
                    "policy \"tenant%d\" permit subject.tenantId == %d;".formatted(i, i));
        }
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(10);
    }

    @Test
    @DisplayName("when subdirectory has no sapl files then empty config is loaded")
    void whenSubdirectoryHasNoSaplFilesThenEmptyConfigIsLoaded() throws IOException {
        val emptyDir = tempDir.resolve("empty-tenant");
        Files.createDirectory(emptyDir);
        createFile(emptyDir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "PROPAGATE" } }
                        """);
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("empty-tenant");
        assertThat(configs.getFirst().saplDocuments()).isEmpty();
        assertThat(configs.getFirst().combiningAlgorithm()).isEqualTo(PERMIT_OVERRIDES);
    }

    @Test
    @DisplayName("when nested subdirectories then only first level is processed")
    void whenNestedSubdirectoriesThenOnlyFirstLevelIsProcessed() throws IOException {
        val parentDir = tempDir.resolve("parent");
        Files.createDirectories(parentDir);
        writePdpJson(parentDir);
        createFile(parentDir.resolve("parent.sapl"), "policy \"parent\" permit true;");

        val nestedDir = parentDir.resolve("nested");
        Files.createDirectories(nestedDir);
        createFile(nestedDir.resolve("nested.sapl"), "policy \"nested\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("parent");
        // Nested directory should not affect parent. DirectoryPDPConfigurationSource
        // ignores subdirs.
        assertThat(configs.getFirst().saplDocuments()).hasSize(1);
    }

    @Test
    @DisplayName("when file deleted in subdirectory then config is reloaded")
    void whenFileDeletedInSubdirectoryThenConfigIsReloaded() throws IOException {
        val subdirPath = tempDir.resolve("modifiable");
        Files.createDirectory(subdirPath);
        writePdpJson(subdirPath);
        val firstPolicy  = subdirPath.resolve("first.sapl");
        val secondPolicy = subdirPath.resolve("second.sapl");
        createFile(firstPolicy, "policy \"first\" permit true;");
        createFile(secondPolicy, "policy \"second\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().saplDocuments()).hasSize(2);

        Files.delete(secondPolicy);

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(configs.size()).isGreaterThanOrEqualTo(2);
            assertThat(configs.getLast().saplDocuments()).hasSize(1);
        });
    }

    private Path createSubdirectoryWithPolicy(String name, CombiningAlgorithm algorithm, String policyFileName,
            String policyContent) throws IOException {
        val subdirPath = tempDir.resolve(name);
        Files.createDirectories(subdirPath);
        createFile(subdirPath.resolve("pdp.json"), """
                { "algorithm": { "votingMode": "%s", "defaultDecision": "%s", "errorHandling": "%s" } }
                """.formatted(algorithm.votingMode().name(), algorithm.defaultDecision().name(),
                algorithm.errorHandling().name()));
        createFile(subdirPath.resolve(policyFileName), policyContent);
        return subdirPath;
    }

    private void createFile(Path path, String content) throws IOException {
        Files.writeString(path, content);
    }

    private void writePdpJson(Path directory) throws IOException {
        createFile(directory.resolve("pdp.json"),
                """
                        {"algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" }}
                        """);
    }

    @Test
    @DisplayName("when directory added after dispose then it is ignored")
    void whenDirectoryAddedAfterDisposeThenItIsIgnored() throws IOException {
        createSubdirectoryWithPolicy("initial", DENY_OVERRIDES, "policy.sapl", "policy \"initial\" permit true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        assertThat(configs).hasSize(1);

        source.close();

        // Try to add a subdirectory after dispose
        val newDir = tempDir.resolve("after-dispose");
        Files.createDirectory(newDir);
        createFile(newDir.resolve("policy.sapl"), "policy \"after-dispose\" deny true;");

        // Wait a bit to ensure watcher would have picked it up if not disposed
        await().during(Duration.ofMillis(800)).atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            val pdpIds = configs.stream().map(PDPConfiguration::pdpId).distinct().toList();
            assertThat(pdpIds).containsExactly("initial");
        });
    }

    @Test
    @DisplayName("when directory deleted after dispose then it is ignored")
    void whenDirectoryDeletedAfterDisposeThenItIsIgnored() throws IOException {
        val removable = tempDir.resolve("removable");
        Files.createDirectory(removable);
        writePdpJson(removable);
        createFile(removable.resolve("policy.sapl"), "policy \"removable\" permit true;");

        source = new MultiDirectoryPDPConfigurationSource(tempDir);
        captureConfigurations(source);

        source.close();

        // Delete the subdirectory after dispose
        deleteDirectory(removable);

        // Wait a bit. No crash should occur.
        await().during(Duration.ofMillis(500)).atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            assertThat(source.isClosed()).isTrue();
        });
    }

    @Test
    @DisplayName("when include root files and root fails to load then subdirectories still work")
    void whenIncludeRootFilesAndRootFailsToLoadThenSubdirectoriesStillWork() throws IOException {
        createSubdirectoryWithPolicy("tenant", DENY_OVERRIDES, "policy.sapl", "policy \"tenant\" permit true;");
        // Create an invalid pdp.json at root level that won't parse.
        // Root source fails silently, tenant succeeds.
        createFile(tempDir.resolve("pdp.json"), "not valid json {{{");
        source = new MultiDirectoryPDPConfigurationSource(tempDir, true);

        val configs = captureConfigurations(source);

        // Only tenant should be loaded (root failed)
        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("tenant");
    }

    @Test
    @DisplayName("when subdirectory fails to load then other subdirectories still work")
    void whenSubdirectoryFailsToLoadThenOtherSubdirectoriesStillWork() throws IOException {
        createSubdirectoryWithPolicy("working", DENY_OVERRIDES, "policy.sapl", "policy \"working\" permit true;");

        // Create a subdirectory with invalid pdp.json
        val failing = tempDir.resolve("failing");
        Files.createDirectory(failing);
        createFile(failing.resolve("pdp.json"), "not valid json {{{");
        createFile(failing.resolve("policy.sapl"), "policy \"failing\" deny true;");
        source = new MultiDirectoryPDPConfigurationSource(tempDir);

        val configs = captureConfigurations(source);

        // Only working should be loaded (failing subdirectory is skipped)
        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("working");
    }

    @Test
    @DisplayName("when include root files and default subdirectory exists then root is not loaded as default")
    void whenIncludeRootFilesAndDefaultSubdirectoryExistsThenRootIsNotLoadedAsDefault() throws IOException {
        // Create a subdirectory named "default" to test the collision scenario
        val defaultDir = tempDir.resolve("default");
        Files.createDirectory(defaultDir);
        createFile(defaultDir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_PERMIT", "defaultDecision": "PERMIT", "errorHandling": "PROPAGATE" } }
                        """);
        createFile(defaultDir.resolve("policy.sapl"), "policy \"from-subdirectory\" permit true;");

        // Create root files that would normally be loaded as "default"
        createFile(tempDir.resolve("pdp.json"),
                """
                        { "algorithm": { "votingMode": "PRIORITY_DENY", "defaultDecision": "DENY", "errorHandling": "PROPAGATE" } }
                        """);
        createFile(tempDir.resolve("policy.sapl"), "policy \"from-root\" deny true;");
        // includeRootFiles=true, but "default" subdirectory exists
        source = new MultiDirectoryPDPConfigurationSource(tempDir, true);

        val configs = captureConfigurations(source);

        // Only one "default" security should exist (from subdirectory, not root)
        assertThat(configs).hasSize(1);
        assertThat(configs.getFirst().pdpId()).isEqualTo("default");
        // Should be PERMIT_OVERRIDES from the subdirectory, not DENY_OVERRIDES from
        // root
        assertThat(configs.getFirst().combiningAlgorithm()).isEqualTo(PERMIT_OVERRIDES);
    }

    private void deleteDirectory(Path directory) throws IOException {
        List<Path> contents;
        try (var stream = Files.walk(directory)) {
            contents = stream.filter(p -> !p.equals(directory)).sorted(Comparator.reverseOrder()).toList();
        }
        for (val path : contents) {
            Files.deleteIfExists(path);
        }
        // On Windows, the child monitor's polling thread may briefly hold a
        // directory handle. Retry until the handle is released between polls.
        await().atMost(Duration.ofSeconds(2)).pollInterval(Duration.ofMillis(100)).untilAsserted(() -> {
            Files.deleteIfExists(directory);
            assertThat(directory).doesNotExist();
        });
    }

}
