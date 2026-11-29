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
package io.sapl.api.functions;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares a method in a class to be a function library usable within SAPL
 * policies.
 * <p>
 * The name defaults to the method name if not explicitly declared as a
 * parameter.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface Function {

    /**
     * @return the function name.
     */
    String name() default "";

    /**
     * @return function documentation
     */
    String docs() default "";

    /**
     * @return function json schema
     */
    String schema() default "";

    /**
     * @return function path to json schema
     */
    String pathToSchema() default "";

    /**
     * An error in an argument of a function call is the result of the call and
     * the function is not invoked. A function that accepts errors is invoked
     * with the error as the argument instead, so that it can inspect or replace
     * it.
     *
     * @return true if the function receives errors as arguments
     */
    boolean acceptsErrors() default false;

}
