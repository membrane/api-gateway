/* Copyright 2024 predic8 GmbH, www.predic8.com

   Licensed under the Apache License, Version 2.0 (the "License");
   you may not use this file except in compliance with the License.
   You may obtain a copy of the License at

   http://www.apache.org/licenses/LICENSE-2.0

   Unless required by applicable law or agreed to in writing, software
   distributed under the License is distributed on an "AS IS" BASIS,
   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
   See the License for the specific language governing permissions and
   limitations under the License. */
package com.predic8.membrane.core.cli;

import com.predic8.membrane.core.util.Pair;
import org.apache.commons.cli.*;
import org.jetbrains.annotations.NotNull;

import java.math.BigInteger;
import java.util.*;

import static java.math.BigInteger.valueOf;
import static org.apache.commons.cli.Option.builder;
import static org.apache.commons.lang3.StringUtils.trim;

public class CliCommand {

    private static final String HELP_OPTION = "h";

    private final String name;
    private final String description;
    private final List<Pair<String, String>> examples;
    private final Map<String, CliCommand> subcommands;
    private Options options;
    private CliCommand parent;
    private CommandLine commandLine;

    public CliCommand(String name, String description) {
        this.name = name;
        this.description = description;
        this.subcommands = new LinkedHashMap<>();
        this.options = withHelp(new Options());
        this.examples = new ArrayList<>();
    }

    public CliCommand addSubcommand(CliCommand command) {
        subcommands.put(command.getName(), command);
        command.parent = this;
        return this;
    }

    public CliCommand addOption(Option option) {
        options.addOption(option);
        return this;
    }

    public CliCommand addExample(String exampleDescription, String exampleCommand) {
        examples.add(new Pair<>(exampleDescription, exampleCommand));
        return this;
    }

    public CliCommand parse(String[] args) throws ParseException {
        if (isCommand(args)) {
            String cmd = args[0];
            if (hasSubcommand(cmd)) {
                return subcommands.get(cmd).parse(Arrays.copyOfRange(args, 1, args.length));
            }
            throw new CommandParseException("Unknown command: " + cmd, this);
        }

        try {
            commandLine = new DefaultParser().parse(options, args);
        } catch (UnrecognizedOptionException e) {
            throw new CommandParseException("Unknown option: " + e.getOption(), this);
        } catch (MissingOptionException e) {
            // Asking for help must work even when required options are missing.
            commandLine = new DefaultParser().parse(optionsWithoutRequired(), args);
            if (!isOptionSet(HELP_OPTION)) {
                throw new MissingRequiredOptionException(e.getMessage(), this);
            }
        }
        rejectUnexpectedArguments();

        return this;
    }

    /**
     * Everything the parser could not assign to an option is an error: nothing reads
     * {@link CommandLine#getArgList()}, so leftovers would be dropped without a word, see issue #3218.
     */
    private void rejectUnexpectedArguments() throws CommandParseException {
        List<String> leftovers = commandLine.getArgList();
        if (!leftovers.isEmpty()) {
            throw new CommandParseException("Unexpected argument: " + String.join(" ", leftovers), this);
        }
    }

    /**
     * Returns a copy of {@code source} that also carries {@code -h}, so that no command can forget
     * to support it. A copy, because {@code source} may be owned - and shared - by the caller.
     */
    private static Options withHelp(Options source) {
        Options copy = new Options().addOption(builder(HELP_OPTION).longOpt("help").desc("Display this text").build());
        source.getOptions().forEach(copy::addOption);
        return copy;
    }

    private Options optionsWithoutRequired() {
        Options relaxed = new Options();
        for (Option option : options.getOptions()) {
            Option copy = (Option) option.clone();
            copy.setRequired(false);
            relaxed.addOption(copy);
        }
        return relaxed;
    }

    private static boolean isCommand(String[] args) {
        return args.length > 0 && !args[0].startsWith("-");
    }

    private boolean hasSubcommand(String cmd) {
        return subcommands.containsKey(cmd);
    }

    String getCommandPath() {
        if (parent == null) {
            return name;
        }
        return parent.getCommandPath() + " " + name;
    }

    public void printHelp() {
        new HelpFormatter().printHelp(getUsageHelp(), getCommandHelp(), options, getExamplesHelp());
    }

    private @NotNull String getUsageHelp() {
        StringBuilder usage = new StringBuilder(getCommandPath());
        if (!subcommands.isEmpty()) {
            usage.append(" <command>");
        }
        if (!options.getOptions().isEmpty()) {
            usage.append(" [options]\n\n");
        }
        return usage.toString();
    }

    private @NotNull String getExamplesHelp() {
        StringBuilder examples = new StringBuilder();
        if (!this.examples.isEmpty()) {
            examples.append("\nExamples:\n");
            this.examples.forEach(example ->
                    examples.append(" ")
                            .append(example.first())
                            .append("\n    ")
                            .append(example.second())
                            .append("\n"));
        }
        return examples.toString();
    }

    private @NotNull String getCommandHelp() {
        StringBuilder commands = new StringBuilder();
        if (!subcommands.isEmpty()) {
            commands.append("Commands:\n");
            subcommands.forEach((cmd, ns) ->
                    commands.append(" ")
                            .append(cmd)
                            .append(" - ")
                            .append(ns.getDescription())
                            .append("\n")
            );
            commands.append("\n");
        }
        if (!options.getOptions().isEmpty()) {
            commands.append("Options:\n");
        }
        return commands.toString();
    }

    public Options getOptions() {
        return options;
    }

    public void setOptions(Options options) {
        this.options = withHelp(options);
    }

    public boolean isOptionSet(String opt) {
        return commandLine != null && commandLine.hasOption(opt);
    }

    public String getOptionValue(String opt) {
        return commandLine != null ? commandLine.getOptionValue(opt) : null;
    }

    /**
     * Returns the values of all occurrences of a repeatable option, in command line order.
     */
    public List<String> getOptionValues(String opt) {
        if (commandLine == null || !commandLine.hasOption(opt))
            return List.of();
        return List.of(commandLine.getOptionValues(opt));
    }

    /**
     * Returns the value of an option with surrounding whitespace removed. Only for file locations
     * and the like; values carrying a secret must be read with {@link #getOptionValue(String)},
     * byte-for-byte.
     */
    public String getTrimmedOptionValue(String opt) {
        return trim(getOptionValue(opt));
    }

    /**
     * Returns the value of a numeric option, or {@code defaultValue} if the option is not set.
     *
     * @throws InvalidOptionValueException if the value is not a number or outside minimum..maximum
     */
    public int getIntOptionValue(String option, int defaultValue, int minimum, int maximum) {
        final String value = getTrimmedOptionValue(option);
        if (value == null) {
            return defaultValue;
        }
        final BigInteger parsed = parseNumber(option, value);
        if (parsed.compareTo(valueOf(minimum)) < 0 || parsed.compareTo(valueOf(maximum)) > 0) {
            throw new InvalidOptionValueException("Invalid value for -%s: %d must be between %d and %d.".formatted(option, parsed, minimum, maximum));
        }
        return parsed.intValueExact();
    }

    /**
     * Parses without a width limit, so that a value too large for an {@code int} is reported as out
     * of range rather than as not being a number.
     */
    private static BigInteger parseNumber(String option, String value) {
        try {
            return new BigInteger(value);
        } catch (NumberFormatException e) {
            throw new InvalidOptionValueException("Invalid value for -%s: '%s' is not a number.".formatted(option, value));
        }
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }
}