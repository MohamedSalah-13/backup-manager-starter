package io.github.mohamedsalah13.backupmanager.cli;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A command's arguments: the file it works on, options that take a value ({@code --to target})
 * and switches ({@code --replace}).
 */
final class Arguments {

    private final List<String> positional = new ArrayList<>();
    private final Map<String, String> values = new HashMap<>();
    private final Set<String> switches = new HashSet<>();

    private Arguments() {
    }

    /**
     * @param valued   the options that take a value, with their short aliases
     * @param flags    the switches
     * @throws UsageException for an option the command does not have, a missing value, or a
     *         secret on the command line
     */
    static Arguments parse(List<String> args, Set<String> valued, Set<String> flags) {
        Arguments parsed = new Arguments();
        for (int i = 0; i < args.size(); i++) {
            String arg = args.get(i);
            if (!arg.startsWith("-") || arg.equals("-")) {
                parsed.positional.add(arg);
                continue;
            }
            String name = arg;
            String inline = null;
            int equals = arg.indexOf('=');
            if (arg.startsWith("--") && equals > 0) {
                name = arg.substring(0, equals);
                inline = arg.substring(equals + 1);
            }
            refuseSecret(name);
            if (valued.contains(name)) {
                String value = inline;
                if (value == null) {
                    if (i + 1 >= args.size()) {
                        throw new UsageException(name + " needs a value");
                    }
                    value = args.get(++i);
                }
                parsed.values.put(name, value);
            } else if (flags.contains(name) && inline == null) {
                parsed.switches.add(name);
            } else {
                throw new UsageException("Unknown option " + name);
            }
        }
        return parsed;
    }

    /**
     * Every user of the machine can read a command line in the process list, and the shell keeps
     * it in its history, so a secret is taken from the environment or typed at a prompt instead.
     */
    private static void refuseSecret(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("-p") || lower.equals("--password") || lower.equals("--db-password")
                || lower.equals("--key")) {
            throw new UsageException(name + " is not accepted: a secret on the command line is visible to"
                    + " every user of the machine in the process list, and stays in the shell's history."
                    + " Set it in an environment variable, or leave it unset to be asked for it.");
        }
    }

    List<String> positional() {
        return positional;
    }

    String value(String name) {
        return values.get(name);
    }

    String value(String name, String alias) {
        String value = values.get(name);
        return value != null ? value : values.get(alias);
    }

    boolean has(String name) {
        return switches.contains(name);
    }

    /** The one file the command works on. */
    String file() {
        if (positional.isEmpty()) {
            throw new UsageException("Name the backup file");
        }
        if (positional.size() > 1) {
            throw new UsageException("One backup file at a time; also given: " + positional.subList(1, positional.size()));
        }
        return positional.get(0);
    }
}
