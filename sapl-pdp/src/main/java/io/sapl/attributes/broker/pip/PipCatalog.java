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
package io.sapl.attributes.broker.pip;

import static io.sapl.api.shared.NameValidator.requireValidLibraryName;
import static io.sapl.compiler.util.KeywordValidator.requireNoKeyword;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jspecify.annotations.Nullable;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.attributes.PolicyInformationPoint;
import io.sapl.api.documentation.LibraryDocumentation;
import io.sapl.api.shared.Match;
import lombok.extern.slf4j.Slf4j;
import lombok.val;

/**
 * The loaded PIPs of an attribute broker and the attribute finders they offer.
 * It checks a PIP before it is loaded and tells which attribute finder serves an
 * invocation. It is not safe for concurrent use: the broker guards it with its
 * lock.
 */
@Slf4j
final class PipCatalog {

    static final String ERROR_ATTRIBUTE_METHOD_NOT_PUBLIC = "Cannot register PIP '%s': the attribute method '%s' is not public.";
    static final String ERROR_ANNOTATION_MISSING          = "PIP class %s is not annotated with @PolicyInformationPoint.";
    static final String ERROR_CATALOG_INVARIANT           = "Catalog invariant violated. Multiple exact matches for '{}'. Falling back to UNDEFINED or repository. The collision rule should have prevented this.";
    static final String ERROR_LOAD_PROCESSOR_FAILED       = "Failed to register PIP '%s': %s";
    static final String ERROR_SPEC_COLLISION              = "Cannot register PIP '%s': attribute '%s' (parameter shape %s) collides with already-registered PIP '%s'.";
    static final String ERROR_SPEC_DECLARED_TWICE         = "Cannot register PIP '%s': attribute '%s' (parameter shape %s) is declared more than once.";

    // In the order the PIPs were loaded.
    private final Map<PipHandle, List<AttributeFinderSpecification>> loaded = new LinkedHashMap<>();

    /**
     * The name a PIP is loaded under.
     *
     * @throws PipLoadException if the class is not annotated or the name is not
     * valid
     */
    static String readNamespace(Object instance) {
        val annotation = instance.getClass().getAnnotation(PolicyInformationPoint.class);
        if (annotation == null) {
            throw new PipLoadException(ERROR_ANNOTATION_MISSING.formatted(instance.getClass().getName()));
        }
        val declared  = annotation.name();
        var namespace = declared;
        if (declared == null || declared.isBlank()) {
            namespace = instance.getClass().getSimpleName();
        }
        try {
            requireValidLibraryName(namespace);
            requireNoKeyword(namespace);
        } catch (IllegalArgumentException e) {
            throw new PipLoadException(ERROR_LOAD_PROCESSOR_FAILED.formatted(namespace, e.getMessage()), e);
        }
        return namespace;
    }

    /**
     * The attribute finders a PIP offers.
     *
     * @throws PipLoadException if an annotated method has an invalid signature
     * or is not public
     */
    static List<AttributeFinderSpecification> extractSpecs(Object instance, String namespace) {
        requireEveryAttributeMethodPublic(instance.getClass(), namespace);
        val specs   = new ArrayList<AttributeFinderSpecification>();
        val methods = instance.getClass().getMethods();
        for (Method method : methods) {
            if (!declaresAnAttribute(method) || forwardsToAnotherMethod(method, methods)) {
                continue;
            }
            try {
                val spec = AttributeMethodSignatureProcessor.processAttributeMethod(instance, namespace, method);
                if (spec != null) {
                    specs.add(spec);
                    log.trace("Processed attribute '{}' ({} fixed parameter(s){})", spec.fullyQualifiedName(),
                            spec.parameterTypes().size(), spec.hasVariableNumberOfArguments() ? " plus varargs" : "");
                }
            } catch (RuntimeException e) {
                val attributeName = namespace + '.' + method.getName();
                log.debug("Failed to process attribute method '{}': {}", attributeName, e.getMessage());
                throw new PipLoadException(ERROR_LOAD_PROCESSOR_FAILED.formatted(attributeName, e.getMessage()), e);
            }
        }
        return specs;
    }

    /**
     * Whether a method is a bridge method that forwards to another of the public
     * methods, which declares the attribute. The compiler copies the annotations
     * of a method to its bridge methods. A bridge for a narrowed return type or
     * parameter type is declared next to the method it forwards to, which declares
     * the attribute as well. A bridge that makes a public method of a class that
     * is not public accessible is the attribute method itself, also when a method
     * next to it overloads it.
     */
    private static boolean forwardsToAnotherMethod(Method method, Method[] methods) {
        if (!method.isBridge()) {
            return false;
        }
        for (val other : methods) {
            if (!other.isBridge() && declaresAnAttribute(other)
                    && other.getDeclaringClass() == method.getDeclaringClass()
                    && other.getName().equals(method.getName())
                    && other.getParameterCount() == method.getParameterCount()
                    && method.getReturnType().isAssignableFrom(other.getReturnType())
                    && acceptsEveryParameterOf(method, other)) {
                return true;
            }
        }
        return false;
    }

    /**
     * An annotated method that is not public is not among the methods the
     * catalog reads, so its attribute would be missing without a word.
     */
    private static void requireEveryAttributeMethodPublic(Class<?> pipClass, String namespace) {
        for (Class<?> type = pipClass; type != null; type = type.getSuperclass()) {
            for (val method : type.getDeclaredMethods()) {
                if (declaresAnAttribute(method) && !Modifier.isPublic(method.getModifiers())) {
                    throw new PipLoadException(
                            ERROR_ATTRIBUTE_METHOD_NOT_PUBLIC.formatted(namespace, method.getName()));
                }
            }
        }
    }

    private static boolean declaresAnAttribute(Method method) {
        return method.isAnnotationPresent(Attribute.class) || method.isAnnotationPresent(EnvironmentAttribute.class);
    }

    /** Whether the bridge method takes every parameter the method it forwards to takes. */
    private static boolean acceptsEveryParameterOf(Method bridge, Method target) {
        val targetTypes = target.getParameterTypes();
        val bridgeTypes = bridge.getParameterTypes();
        for (int index = 0; index < targetTypes.length; index++) {
            if (!bridgeTypes[index].isAssignableFrom(targetTypes[index])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks that no attribute finder of a PIP collides with another one of the
     * same PIP or with one of a loaded PIP.
     *
     * @param replaced a loaded PIP that is left out, because the new one takes its
     * place, or {@code null}
     * @throws PipLoadException if one collides
     */
    void check(String namespace, List<AttributeFinderSpecification> specs, @Nullable PipHandle replaced) {
        checkAmongThemselves(namespace, specs);
        for (val entry : loaded.entrySet()) {
            if (entry.getKey() != replaced) {
                checkAgainstLoaded(namespace, specs, entry.getKey(), entry.getValue());
            }
        }
    }

    private static void checkAmongThemselves(String namespace, List<AttributeFinderSpecification> specs) {
        for (int index = 0; index < specs.size(); index++) {
            val candidate = specs.get(index);
            for (val earlier : specs.subList(0, index)) {
                if (candidate.collidesWith(earlier)) {
                    throw new PipLoadException(ERROR_SPEC_DECLARED_TWICE.formatted(namespace, candidate.attributeName(),
                            shapeOf(candidate)));
                }
            }
        }
    }

    private static void checkAgainstLoaded(String namespace, List<AttributeFinderSpecification> specs,
            PipHandle loadedPip, List<AttributeFinderSpecification> loadedSpecs) {
        for (val candidate : specs) {
            for (val existing : loadedSpecs) {
                if (candidate.collidesWith(existing)) {
                    throw new PipLoadException(ERROR_SPEC_COLLISION.formatted(namespace, candidate.attributeName(),
                            shapeOf(candidate), loadedPip.pipName()));
                }
            }
        }
    }

    void add(PipHandle handle, List<AttributeFinderSpecification> specs) {
        loaded.put(handle, List.copyOf(specs));
    }

    /** @return whether the PIP was loaded */
    boolean remove(PipHandle handle) {
        return loaded.remove(handle) != null;
    }

    boolean contains(PipHandle handle) {
        return loaded.containsKey(handle);
    }

    Set<PipHandle> handles() {
        return Set.copyOf(loaded.keySet());
    }

    List<LibraryDocumentation> documentation() {
        return loaded.keySet().stream().map(PipHandle::documentation).toList();
    }

    /**
     * The attribute finder that serves an invocation: the one that matches its
     * arguments exactly, otherwise one with a variable number of arguments. By
     * the collision rule at most one matches exactly.
     *
     * @return the attribute finder, or {@code null} if no loaded PIP serves the
     * invocation
     */
    @Nullable
    AttributeFinderSpecification resolve(AttributeFinderInvocation invocation) {
        AttributeFinderSpecification exact   = null;
        AttributeFinderSpecification varargs = null;
        for (val specs : loaded.values()) {
            for (val spec : specs) {
                val match = spec.matches(invocation);
                if (match == Match.EXACT_MATCH) {
                    if (exact != null) {
                        log.error(ERROR_CATALOG_INVARIANT, invocation.attributeName().full());
                        return null;
                    }
                    exact = spec;
                } else if (match == Match.VARARGS_MATCH && varargs == null) {
                    varargs = spec;
                }
            }
        }
        return exact != null ? exact : varargs;
    }

    private static String shapeOf(AttributeFinderSpecification spec) {
        val arity = spec.parameterTypes().size();
        return spec.hasVariableNumberOfArguments() ? arity + "+ varargs" : String.valueOf(arity);
    }
}
