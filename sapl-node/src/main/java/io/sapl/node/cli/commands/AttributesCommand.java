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
package io.sapl.node.cli.commands;

import picocli.CommandLine.Command;

import java.util.concurrent.Callable;

/**
 * Groups the commands of the Attribute API: read, write, delete, list and
 * count.
 */
@Command(name = "attributes", mixinStandardHelpOptions = true, header = "Read, write, delete, list and count attribute values.", description = {
        " Reads, writes, deletes, lists and counts the attribute values of a running SAPL node through its Attribute API.",
        " Every option that takes JSON must be exactly one JSON value. Write a text in quotes, e.g. --entity '\"alice\"'.",
        " Run sapl attributes <command> --help for the options of a command." }, subcommands = {
                ReadAttributeCommand.class, WriteAttributeCommand.class, DeleteAttributeCommand.class,
                ListAttributeCommand.class, CountAttributeCommand.class })
public class AttributesCommand implements Callable<Integer> {
    @Override
    public Integer call() throws Exception {
        return 0;
    }
}
