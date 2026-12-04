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

import io.sapl.api.attributes.Attribute;
import io.sapl.api.shared.ValueKindNames;
import io.sapl.api.attributes.AttributeAccessContext;
import io.sapl.api.attributes.AttributeFinderInvocation;
import io.sapl.api.attributes.EnvironmentAttribute;
import io.sapl.api.model.Value;
import io.sapl.api.stream.Stream;
import io.sapl.api.stream.Streams;
import lombok.experimental.UtilityClass;
import lombok.val;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

import static io.sapl.compiler.util.KeywordValidator.requireNoKeyword;

/**
 * Reflective registration helper. Inspects a PIP class for methods
 * annotated with {@link io.sapl.api.attributes.Attribute} or
 * {@link io.sapl.api.attributes.EnvironmentAttribute} and, for each,
 * builds a {@link AttributeFinderSpecification} bound to the
 * supplied PIP instance.
 * <p>
 * Accepted return types:
 * <ul>
 * <li>{@link Stream}{@code <Value>} for streaming attributes. The
 * spec returns the stream as the PIP produces it.</li>
 * <li>{@link Value} (or any subtype) for one-shot attributes. The
 * spec wraps the returned value in {@link Streams#just(Value)} so
 * the broker always sees a {@code Stream<Value>}.</li>
 * </ul>
 * Any other return type causes registration to fail with
 * {@link IllegalStateException}.
 * <p>
 * Parameter rules (positional, entity excluded for environment
 * attributes): the optional {@link AttributeAccessContext} comes
 * first, followed by fixed {@link Value} parameters, optionally
 * ending in a varargs of a {@link Value} subtype. Argument-count
 * mismatches and per-parameter type mismatches surface as
 * single-emit error streams rather than thrown exceptions, so a
 * misconfigured policy never crashes the dispatcher.
 */
@UtilityClass
public class AttributeMethodSignatureProcessor {

    public static final String ERROR_ATTRIBUTE_EXECUTION_TEMPLATE   = "Attribute '%s' execution failed: %s";
    public static final String ERROR_ATTRIBUTE_NOT_STATIC           = "Attribute method '%s' must be static when no PIP instance is provided.";
    public static final String ERROR_ATTRIBUTE_RETURNED_NULL        = "Attribute '%s' returned Java null. A PIP that returns a Value must return Value.UNDEFINED or Value.error explicitly.";
    public static final String ERROR_BAD_PARAMETER_TYPE             = "Attributes must only have Value or its Sub-Types as parameters, but found: %s.";
    public static final String ERROR_BAD_RETURN_TYPE                = "Attribute method must return Stream<Value> or a Value subtype, but returns: %s.";
    public static final String ERROR_BAD_VARARGS_PARAMETER_TYPE     = "Varargs array must have Value or its Sub-Types as component type, but found: %s.";
    public static final String ERROR_ENTITY_TYPE_TEMPLATE           = "The entity of the attribute '%%s' must be %s, but was %%s.";
    public static final String ERROR_EXACT_ARG_COUNT_TEMPLATE       = "The attribute '%%s' takes exactly %s arguments, but received %%s.";
    public static final String ERROR_FAILED_TO_CREATE_METHOD_HANDLE = "Failed to create MethodHandle for attribute: %s.";
    public static final String ERROR_MIN_ARG_COUNT_TEMPLATE         = "The attribute '%%s' takes at least %s arguments, but received %%s.";
    public static final String ERROR_TYPE_TEMPLATE                  = "The argument %s of the attribute '%%s' must be %s, but was %%s.";
    public static final String ERROR_VARARG_TYPE_TEMPLATE           = "The variable argument %%2$s of the attribute '%%1$s' must be %s, but was %%3$s.";

    /**
     * Processes a method to create a {@link AttributeFinderSpecification}.
     *
     * @param pipInstance the PIP instance to bind instance methods to,
     * or null for static methods
     * @param namespace the namespace prefix for the attribute
     * @param method the method annotated with {@link Attribute} or
     * {@link EnvironmentAttribute}
     * @return a specification for the method, or null if the method is
     * not annotated as an attribute
     * @throws IllegalStateException if the method is invalid (non-static
     * without instance, bad parameter or return type)
     * @throws IllegalArgumentException if the attribute name needs backticks
     * in a policy
     */
    public static AttributeFinderSpecification processAttributeMethod(Object pipInstance, String namespace,
            Method method) {
        val hasAttribute            = method.isAnnotationPresent(Attribute.class);
        val hasEnvironmentAttribute = method.isAnnotationPresent(EnvironmentAttribute.class);

        if (!hasAttribute && !hasEnvironmentAttribute) {
            return null;
        }

        validateStaticMethodRequirement(pipInstance, method);
        val returnsStream = validateAndClassifyReturnType(method);

        val name          = extractAttributeName(method, hasAttribute);
        val signatureInfo = extractSignature(method, hasEnvironmentAttribute);

        try {
            val attributeFinder = createAttributeFinderForMethod(pipInstance, method, signatureInfo, returnsStream);
            val specification   = new AttributeFinderSpecification(namespace, name, hasEnvironmentAttribute,
                    signatureInfo.parameterTypes, signatureInfo.varArgsParameterType, attributeFinder);
            requireNoKeyword(name);
            return specification;
        } catch (IllegalAccessException exception) {
            throw new IllegalStateException(ERROR_FAILED_TO_CREATE_METHOD_HANDLE.formatted(name), exception);
        }
    }

    private static String extractAttributeName(Method method, boolean hasAttribute) {
        if (hasAttribute) {
            val annotation = method.getAnnotation(Attribute.class);
            return annotationNameOrMethodName(annotation.name(), method);
        }
        val annotation = method.getAnnotation(EnvironmentAttribute.class);
        return annotationNameOrMethodName(annotation.name(), method);
    }

    private static void validateStaticMethodRequirement(Object pipInstance, Method method) {
        if (pipInstance == null && !Modifier.isStatic(method.getModifiers())) {
            throw new IllegalStateException(ERROR_ATTRIBUTE_NOT_STATIC.formatted(method.getName()));
        }
    }

    /**
     * Validates the return type is either {@code Stream<Value>} (or a
     * subtype of {@link Value} as the type argument) or a raw
     * {@link Value} subtype. Returns {@code true} when the method
     * returns a Stream, {@code false} when it returns a bare Value.
     */
    private static boolean validateAndClassifyReturnType(Method method) {
        val returnType = method.getGenericReturnType();

        if (returnType instanceof Class<?> clazz && Value.class.isAssignableFrom(clazz)) {
            return false;
        }

        if (returnType instanceof ParameterizedType paramType && Stream.class.equals(paramType.getRawType())) {
            val typeArgs = paramType.getActualTypeArguments();
            if (typeArgs.length == 1 && isAssignableToValue(typeArgs[0])) {
                return true;
            }
        }

        throw new IllegalStateException(ERROR_BAD_RETURN_TYPE.formatted(returnType.getTypeName()));
    }

    private static boolean isAssignableToValue(Type type) {
        if (type instanceof Class<?> clazz) {
            return Value.class.isAssignableFrom(clazz);
        }
        return false;
    }

    private static SignatureInfo extractSignature(Method method, boolean isEnvironmentAttribute) {
        val parameters = method.getParameters();
        var startIndex = determineStartIndex(parameters, isEnvironmentAttribute);

        if (startIndex < parameters.length && parameters[startIndex].getType().equals(AttributeAccessContext.class)) {
            startIndex++;
        }

        val                    parameterTypes       = new ArrayList<Class<? extends Value>>();
        Class<? extends Value> varArgsParameterType = null;

        for (int i = startIndex; i < parameters.length; i++) {
            val parameterType   = parameters[i].getType();
            val isLastParameter = i == parameters.length - 1;

            if (Value.class.isAssignableFrom(parameterType)) {
                parameterTypes.add(asValueClass(parameterType));
            } else if (isLastParameter && parameterType.isArray()) {
                varArgsParameterType = extractVarArgsType(parameterType);
            } else {
                throw new IllegalStateException(ERROR_BAD_PARAMETER_TYPE.formatted(parameterType.getSimpleName()));
            }
        }

        return new SignatureInfo(parameterTypes, varArgsParameterType);
    }

    private static int determineStartIndex(Parameter[] parameters, boolean isEnvironmentAttribute) {
        if (isEnvironmentAttribute || parameters.length == 0) {
            return 0;
        }

        val firstParamType = parameters[0].getType();
        if (Value.class.isAssignableFrom(firstParamType)) {
            return 1;
        }

        throw new IllegalStateException(ERROR_BAD_PARAMETER_TYPE.formatted(firstParamType.getSimpleName()));
    }

    private static Class<? extends Value> extractVarArgsType(Class<?> arrayType) {
        val componentType = arrayType.getComponentType();

        if (!Value.class.isAssignableFrom(componentType)) {
            throw new IllegalStateException(ERROR_BAD_VARARGS_PARAMETER_TYPE.formatted(componentType.getSimpleName()));
        }

        return asValueClass(componentType);
    }

    @SuppressWarnings("unchecked")
    private static Class<? extends Value> asValueClass(Class<?> clazz) {
        return (Class<? extends Value>) clazz;
    }

    static AttributeFinder createAttributeFinderForMethod(Object pipInstance, Method method,
            SignatureInfo signatureInfo, boolean returnsStream) throws IllegalAccessException {

        val methodHandle     = prepareMethodHandle(pipInstance, method, signatureInfo);
        val invocationConfig = new InvocationConfig(method, signatureInfo);

        return invocation -> {
            val arguments = invocation.arguments().toArray(new Value[0]);

            val validationError = validateArgumentCount(invocationConfig, invocation.attributeName().full(),
                    arguments.length);
            if (validationError != null) {
                return Streams.just(validationError);
            }

            val entityError = validateEntityType(invocationConfig, invocation);
            if (entityError != null) {
                return Streams.just(entityError);
            }

            val methodParameters = buildMethodParameters(invocationConfig, invocation, arguments);
            if (methodParameters instanceof Value errorValue) {
                return Streams.just(errorValue);
            }

            Object result;
            try {
                result = methodHandle.invokeWithArguments((Object[]) methodParameters);
            } catch (RuntimeException | Error e) {
                // Let runtime failures (including transient connect-time / send-time
                // exceptions from the PIP body) propagate. The AttributeStream's
                // retry burst recovers them under backoff. Errors propagate
                // unconditionally per JLS.
                throw e;
            } catch (Throwable t) {
                // Checked exceptions are unusual via MethodHandle.invokeWithArguments
                // but the JLS allows them. Treat as an inline error rather than a
                // retry candidate. The typical source is a misdeclared throws clause
                // on the PIP method, which is deterministic and would just exhaust
                // retries.
                return Streams.just(Value.error(ERROR_ATTRIBUTE_EXECUTION_TEMPLATE
                        .formatted(invocation.attributeName().full(), t.getMessage())));
            }
            if (result == null) {
                return Streams
                        .just(Value.error(ERROR_ATTRIBUTE_RETURNED_NULL.formatted(invocation.attributeName().full())));
            }
            return convertResultToStream(result, returnsStream);
        };
    }

    private static MethodHandle prepareMethodHandle(Object pipInstance, Method method, SignatureInfo signatureInfo)
            throws IllegalAccessException {
        val isStaticMethod = Modifier.isStatic(method.getModifiers());

        var methodHandle = MethodHandles.lookup().unreflect(method);

        if (!isStaticMethod && pipInstance != null) {
            methodHandle = methodHandle.bindTo(pipInstance);
        }

        if (signatureInfo.varArgsParameterType != null) {
            methodHandle = methodHandle.asFixedArity();
        }

        return methodHandle;
    }

    private static Value validateArgumentCount(InvocationConfig config, String attributeName, int argumentCount) {
        if (config.hasVarArgs) {
            if (argumentCount < config.minArgCount) {
                return Value.error(config.minArgCountError.formatted(attributeName, argumentCount));
            }
        } else {
            if (argumentCount != config.minArgCount) {
                return Value.error(config.exactArgCountError.formatted(attributeName, argumentCount));
            }
        }
        return null;
    }

    private static Value validateEntityType(InvocationConfig config, AttributeFinderInvocation invocation) {
        if (config.entityType == null || config.entityType.isInstance(invocation.entity())) {
            return null;
        }
        return Value.error(config.entityTypeError.formatted(invocation.attributeName().full(),
                ValueKindNames.of(invocation.entity())));
    }

    private static Object buildMethodParameters(InvocationConfig config, AttributeFinderInvocation invocation,
            Value[] arguments) {
        val methodParameters = new Object[config.methodParameterCount];
        int paramIndex       = 0;

        paramIndex = addContextParameters(methodParameters, paramIndex, config, invocation);

        val fixedParamsResult = addFixedParameters(methodParameters, paramIndex, config,
                invocation.attributeName().full(), arguments);
        if (fixedParamsResult instanceof Value errorValue) {
            return errorValue;
        }
        paramIndex = (Integer) fixedParamsResult;

        if (config.hasVarArgs) {
            val varArgsResult = addVarArgsParameters(methodParameters, paramIndex, config,
                    invocation.attributeName().full(), arguments);
            if (varArgsResult instanceof Value errorValue) {
                return errorValue;
            }
        }

        return methodParameters;
    }

    private static int addContextParameters(Object[] methodParameters, int paramIndex, InvocationConfig config,
            AttributeFinderInvocation invocation) {
        if (config.hasEntityParam) {
            methodParameters[paramIndex++] = invocation.entity();
        }
        if (config.hasAttributeAccessContextParam) {
            methodParameters[paramIndex++] = invocation.ctx();
        }
        return paramIndex;
    }

    private static Object addFixedParameters(Object[] methodParameters, int startIndex, InvocationConfig config,
            String attributeName, Value[] arguments) {
        int paramIndex = startIndex;
        for (int i = 0; i < config.minArgCount; i++) {
            val argument     = arguments[i];
            val expectedType = config.parameterTypes.get(i);

            if (!expectedType.isInstance(argument)) {
                return Value.error(
                        config.fixedParamErrorTemplates[i].formatted(attributeName, ValueKindNames.of(argument)));
            }

            methodParameters[paramIndex++] = argument;
        }
        return paramIndex;
    }

    private static Object addVarArgsParameters(Object[] methodParameters, int paramIndex, InvocationConfig config,
            String attributeName, Value[] arguments) {
        val varArgsCount = arguments.length - config.minArgCount;
        val varArgsArray = Array.newInstance(config.varArgsParameterType, varArgsCount);

        for (int i = 0; i < varArgsCount; i++) {
            val argument = arguments[config.minArgCount + i];

            if (!config.varArgsParameterType.isInstance(argument)) {
                return Value.error(config.varArgErrorTemplate.formatted(attributeName, i, ValueKindNames.of(argument)));
            }

            Array.set(varArgsArray, i, argument);
        }

        methodParameters[paramIndex] = varArgsArray;
        return paramIndex;
    }

    @SuppressWarnings("unchecked")
    private static Stream<Value> convertResultToStream(Object result, boolean returnsStream) {
        if (returnsStream) {
            return (Stream<Value>) result;
        }
        return Streams.just((Value) result);
    }

    private static String annotationNameOrMethodName(String nameFromAnnotation, Method method) {
        if (null != nameFromAnnotation && !nameFromAnnotation.isBlank()) {
            return nameFromAnnotation;
        }
        return method.getName();
    }

    private record SignatureInfo(
            List<Class<? extends Value>> parameterTypes,
            Class<? extends Value> varArgsParameterType) {}

    private record InvocationConfig(
            int minArgCount,
            boolean hasVarArgs,
            boolean hasEntityParam,
            boolean hasAttributeAccessContextParam,
            int methodParameterCount,
            List<Class<? extends Value>> parameterTypes,
            Class<? extends Value> varArgsParameterType,
            String[] fixedParamErrorTemplates,
            String exactArgCountError,
            String minArgCountError,
            String varArgErrorTemplate,
            Class<?> entityType,
            String entityTypeError) {

        @Override
        public String toString() {
            return "InvocationConfig[minArgCount=" + minArgCount + ", hasVarArgs=" + hasVarArgs + ", hasEntityParam="
                    + hasEntityParam + ", hasAttributeAccessContextParam=" + hasAttributeAccessContextParam
                    + ", methodParameterCount=" + methodParameterCount + ", parameterTypes=" + parameterTypes
                    + ", varArgsParameterType=" + varArgsParameterType + ", fixedParamErrorTemplates="
                    + Arrays.toString(fixedParamErrorTemplates) + ", exactArgCountError=" + exactArgCountError
                    + ", minArgCountError=" + minArgCountError + ", varArgErrorTemplate=" + varArgErrorTemplate
                    + ", entityType=" + entityType + ", entityTypeError=" + entityTypeError + "]";
        }

        InvocationConfig(Method method, SignatureInfo signatureInfo) {
            this(signatureInfo.parameterTypes.size(), signatureInfo.varArgsParameterType != null,
                    hasEntityParameter(method), hasAttributeAccessContextParameter(method),
                    calculateMethodParameterCount(method, signatureInfo.varArgsParameterType != null,
                            signatureInfo.parameterTypes.size()),
                    signatureInfo.parameterTypes, signatureInfo.varArgsParameterType,
                    buildTypeErrorTemplates(signatureInfo.parameterTypes.toArray(new Class[0])),
                    ERROR_EXACT_ARG_COUNT_TEMPLATE.formatted(signatureInfo.parameterTypes.size()),
                    ERROR_MIN_ARG_COUNT_TEMPLATE.formatted(signatureInfo.parameterTypes.size()),
                    signatureInfo.varArgsParameterType != null
                            ? ERROR_VARARG_TYPE_TEMPLATE
                                    .formatted(ValueKindNames.of(signatureInfo.varArgsParameterType))
                            : null,
                    entityTypeOf(method), entityTypeErrorOf(method));
        }

        @Override
        public int hashCode() {
            return Objects.hash(minArgCount, hasVarArgs, hasEntityParam, hasAttributeAccessContextParam,
                    methodParameterCount, parameterTypes, varArgsParameterType,
                    Arrays.hashCode(fixedParamErrorTemplates), exactArgCountError, minArgCountError,
                    varArgErrorTemplate, entityType, entityTypeError);
        }

        @Override
        public boolean equals(Object o) {
            return this == o
                    || (o instanceof InvocationConfig(var oMinArgCount, var oHasVarArgs, var oHasEntityParam, var oHasAttrCtxParam, var oMethodParamCount, var oParamTypes, var oVarArgsParamType, var oFixedParamErrors, var oExactArgError, var oMinArgError, var oVarArgError, var oEntityType, var oEntityTypeError)
                            && minArgCount == oMinArgCount && hasVarArgs == oHasVarArgs
                            && hasEntityParam == oHasEntityParam && hasAttributeAccessContextParam == oHasAttrCtxParam
                            && methodParameterCount == oMethodParamCount && Objects.equals(parameterTypes, oParamTypes)
                            && Objects.equals(varArgsParameterType, oVarArgsParamType)
                            && Arrays.equals(fixedParamErrorTemplates, oFixedParamErrors)
                            && Objects.equals(exactArgCountError, oExactArgError)
                            && Objects.equals(minArgCountError, oMinArgError)
                            && Objects.equals(varArgErrorTemplate, oVarArgError)
                            && Objects.equals(entityType, oEntityType)
                            && Objects.equals(entityTypeError, oEntityTypeError));
        }

        private static int calculateMethodParameterCount(Method method, boolean hasVarArgs, int minArgCount) {
            int count = 0;
            if (hasEntityParameter(method)) {
                count++;
            }
            if (hasAttributeAccessContextParameter(method)) {
                count++;
            }
            count += hasVarArgs ? minArgCount + 1 : minArgCount;
            return count;
        }

        private static Class<?> entityTypeOf(Method method) {
            if (!hasEntityParameter(method)) {
                return null;
            }
            return method.getParameterTypes()[0];
        }

        private static String entityTypeErrorOf(Method method) {
            if (!hasEntityParameter(method)) {
                return null;
            }
            return ERROR_ENTITY_TYPE_TEMPLATE.formatted(ValueKindNames.of(method.getParameterTypes()[0]));
        }

        private static boolean hasEntityParameter(Method method) {
            if (method.isAnnotationPresent(EnvironmentAttribute.class)) {
                return false;
            }
            val parameters = method.getParameters();
            if (parameters.length == 0) {
                return false;
            }
            return Value.class.isAssignableFrom(parameters[0].getType());
        }

        private static boolean hasAttributeAccessContextParameter(Method method) {
            val parameters     = method.getParameters();
            val hasEntityParam = hasEntityParameter(method);
            val checkIndex     = hasEntityParam ? 1 : 0;

            if (parameters.length <= checkIndex) {
                return false;
            }

            return AttributeAccessContext.class.equals(parameters[checkIndex].getType());
        }

        private static String[] buildTypeErrorTemplates(Class<?>[] expectedTypes) {
            val templates = new String[expectedTypes.length];
            for (int i = 0; i < expectedTypes.length; i++) {
                templates[i] = ERROR_TYPE_TEMPLATE.formatted(i, ValueKindNames.of(expectedTypes[i]));
            }
            return templates;
        }
    }
}
