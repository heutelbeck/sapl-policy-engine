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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.sapl.api.attributes.Attribute;
import io.sapl.api.attributes.EnvironmentAttribute;
import lombok.experimental.UtilityClass;
import lombok.val;

/**
 * The methods of a PIP class that declare an attribute, each once: the ones
 * the attribute broker serves and the documentation lists.
 */
@UtilityClass
public class AttributeMethods {

    /**
     * The public methods of a PIP class, inherited ones included, that declare an
     * attribute. A bridge method that only forwards to another of them is left
     * out.
     *
     * @param pipClass the class of the PIP
     * @return the attribute methods
     */
    public static List<Method> of(Class<?> pipClass) {
        val methods          = pipClass.getMethods();
        val attributeMethods = new ArrayList<Method>();
        for (val method : methods) {
            if (declaresAnAttribute(method) && !forwardsToAnotherMethod(method, methods)) {
                attributeMethods.add(method);
            }
        }
        return attributeMethods;
    }

    static boolean declaresAnAttribute(Method method) {
        return method.isAnnotationPresent(Attribute.class) || method.isAnnotationPresent(EnvironmentAttribute.class);
    }

    static boolean declaresBothKinds(Method method) {
        return method.isAnnotationPresent(Attribute.class) && method.isAnnotationPresent(EnvironmentAttribute.class);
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
}
