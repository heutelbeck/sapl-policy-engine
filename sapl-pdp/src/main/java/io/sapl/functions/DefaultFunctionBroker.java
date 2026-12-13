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
package io.sapl.functions;

import static io.sapl.api.shared.NameValidator.requireValidLibraryName;
import static io.sapl.compiler.util.KeywordValidator.requireNoKeyword;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.ReentrantLock;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

import io.sapl.api.functions.FunctionBroker;
import io.sapl.api.functions.FunctionInvocation;
import io.sapl.api.functions.FunctionLibrary;
import io.sapl.api.functions.FunctionSpecification;
import io.sapl.api.functions.ResolvedFunction;
import io.sapl.api.model.Value;
import io.sapl.api.shared.FullyQualifiedName;
import io.sapl.api.shared.Match;

import lombok.Getter;
import lombok.val;

/**
 * Default implementation of function broker managing registration and
 * invocation of SAPL functions from function
 * libraries.
 * <p>
 * Threading Model:
 * <ul>
 * <li>Library loading is typically performed at application startup before
 * policy evaluation begins</li>
 * <li>Function evaluation is lock-free and supports thousands of concurrent
 * calls for optimal performance in reactive
 * policy evaluation</li>
 * <li>Dynamic runtime library loading is supported but rare. For atomic
 * multi-library updates, create a new broker
 * instance and swap references</li>
 * </ul>
 * <p>
 * Concurrency: Per-function registration is atomic via
 * ConcurrentHashMap.compute(). Concurrent dynamic loading of
 * different functions is safe. Loading the same function concurrently will
 * result in collision detection on one thread.
 */
public class DefaultFunctionBroker implements FunctionBroker {

    static final String ERROR_FUNCTION_COLLISION             = "Function collision error for '%s'. A call could not tell it apart from a loaded function of the same name.";
    static final String ERROR_LIBRARY_INSTANCE_NULL          = "Library instance must not be null.";
    static final String ERROR_NO_FUNCTION_LIBRARY_ANNOTATION = "Provided class has no @FunctionLibrary annotation.";

    private static final int DEFAULT_CACHE_SIZE = 10_000;

    // Immutable snapshot, replaced as a whole under loadLock so that evaluations
    // observe either none or all functions of a library.
    private volatile Map<String, List<LoadedFunction>> functionIndex = Map.of();
    private final ReentrantLock                        loadLock      = new ReentrantLock();
    private final Cache<FunctionInvocation, Value>     functionCache;

    public DefaultFunctionBroker() {
        this(DEFAULT_CACHE_SIZE);
    }

    public DefaultFunctionBroker(int functionCacheSize) {
        this.functionCache = functionCacheSize > 0 ? Caffeine.newBuilder().maximumSize(functionCacheSize).build()
                : null;
    }

    @Getter
    private final List<Class<?>> registeredLibraries = new CopyOnWriteArrayList<>();

    /**
     * Loads a function library from the supplied instance.
     * <p>
     * The instance's class must be annotated with {@link FunctionLibrary}. All
     * methods annotated as functions are registered. Static and instance
     * methods are both supported.
     * <p>
     * Atomic: either every function of the library is registered, or the call
     * throws and nothing of the library is registered.
     * <p>
     * Thread-safety: safe to call during initialization. Concurrent loading
     * of different libraries is supported. Collision detection ensures
     * duplicate function signatures are rejected.
     * <p>
     * A result computed before a load stays in the function cache. Where the
     * load makes another function the match of a call, the call still yields
     * the result of the function before. Load all libraries before the broker
     * is used, and take a new broker for a different set of libraries.
     *
     * @param libraryInstance the object instance containing function methods
     * @throws IllegalStateException if the class lacks {@link FunctionLibrary}
     * or a function method has an invalid signature
     * @throws IllegalArgumentException if {@code libraryInstance} is null, the
     * library name or a function name is invalid or needs backticks in a policy,
     * or a function signature collides with one already registered
     */
    @Override
    public void load(Object libraryInstance) {
        if (libraryInstance == null) {
            throw new IllegalArgumentException(ERROR_LIBRARY_INSTANCE_NULL);
        }
        val libraryType   = libraryInstance.getClass();
        val libAnnotation = libraryType.getAnnotation(FunctionLibrary.class);

        if (libAnnotation == null) {
            throw new IllegalStateException(ERROR_NO_FUNCTION_LIBRARY_ANNOTATION);
        }

        var libName = libAnnotation.name();
        if (libName.isBlank()) {
            libName = libraryType.getSimpleName();
        }

        requireValidLibraryName(libName);
        requireNoKeyword(libName);

        val specifications = new ArrayList<FunctionSpecification>();
        for (Method method : libraryType.getDeclaredMethods()) {
            val spec = MethodSignatureProcessor.functionSpecification(libraryInstance, libName, method);
            if (spec != null) {
                specifications.add(spec);
            }
        }
        loadLock.lock();
        try {
            register(specifications);
            registeredLibraries.add(libraryType);
        } finally {
            loadLock.unlock();
        }
    }

    void loadFunction(FunctionSpecification functionSpecification) {
        loadLock.lock();
        try {
            register(List.of(functionSpecification));
        } finally {
            loadLock.unlock();
        }
    }

    // Caller holds loadLock. Validates all specifications against the current
    // index and each other before publishing the extended index.
    private void register(List<FunctionSpecification> specifications) {
        val updated = new HashMap<String, List<LoadedFunction>>(functionIndex);
        for (val specification : specifications) {
            updated.compute(specification.functionName(), (functionName, functions) -> {
                val existing = functions != null ? functions : List.<LoadedFunction>of();
                validateNoCollision(existing, specification);
                val extended = new ArrayList<LoadedFunction>(existing);
                extended.add(new LoadedFunction(specification, resolvedFunction(specification)));
                return List.copyOf(extended);
            });
        }
        functionIndex = Map.copyOf(updated);
    }

    private void validateNoCollision(List<LoadedFunction> existingFunctions, FunctionSpecification newFunction) {
        for (val existing : existingFunctions) {
            if (existing.specification().collidesWith(newFunction)) {
                throw new IllegalArgumentException(ERROR_FUNCTION_COLLISION.formatted(newFunction.functionName()));
            }
        }
    }

    /**
     * Resolves a call to the loaded function that takes its arguments. A
     * function with exactly as many parameters as the call has arguments comes
     * before one that takes them as variable arguments. Lock-free.
     *
     * @param functionName the fully qualified name of the called function
     * @param argumentCount the number of arguments of the call
     * @return the function, or empty if no loaded function has the name and
     * takes this number of arguments
     */
    @Override
    public Optional<ResolvedFunction> resolve(FullyQualifiedName functionName, int argumentCount) {
        ResolvedFunction bestFunction = null;
        var              bestMatch    = Match.NO_MATCH;
        for (val loaded : functionIndex.getOrDefault(functionName.full(), List.of())) {
            val match = loaded.specification().matches(functionName.full(), argumentCount);
            if (match.isBetterThan(bestMatch)) {
                bestMatch    = match;
                bestFunction = loaded.function();
            }
        }
        return Optional.ofNullable(bestFunction);
    }

    private ResolvedFunction resolvedFunction(FunctionSpecification specification) {
        val functionName = new FullyQualifiedName(specification.functionName());
        return new ResolvedFunction(
                arguments -> evaluate(specification, new FunctionInvocation(functionName, arguments)),
                specification.acceptsErrors());
    }

    private Value evaluate(FunctionSpecification specification, FunctionInvocation invocation) {
        if (functionCache == null) {
            return specification.function().apply(invocation);
        }
        return functionCache.get(invocation, specification.function());
    }

    private record LoadedFunction(FunctionSpecification specification, ResolvedFunction function) {}

}
