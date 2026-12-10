/*
 * Copyright 2013-2026 consulo.io
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package consulo.cmake.service.project;

import consulo.util.io.FileUtil;
import jakarta.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the output of a failed {@code cmake} configure for the cache variables which would let it pass.
 * <ul>
 * <li>An error raised in the {@code else()} of an {@code if(A) / elseif(B)} chain asks for one of {@code A}, {@code B}
 * - the {@code TARGET_X64} of a project which only tests for it - and one raised under {@code if(NOT A)} asks for {@code A}.</li>
 * <li>A {@code find_package} which found nothing asks for the {@code <Package>_DIR} it names.</li>
 * <li>A find module which found nothing asks for the variables it lists as missing.</li>
 * </ul>
 *
 * @author VISTALL
 * @since 2026-12-10
 */
public final class CMakeConfigureOutput {
    /**
     * A cache variable which could let the configure pass. A switch comes with the value which turns it on, a path
     * with no value, for the user to give one.
     */
    public record Suggestion(String name, String value) {
        public boolean isSwitch() {
            return !value.isEmpty();
        }
    }

    /**
     * Where the error was raised and what could let it pass.
     */
    public record Result(@Nullable File file, int line, List<Suggestion> suggestions) {
    }

    private static final Pattern ERROR_AT = Pattern.compile("^CMake Error at (.+?):(\\d+) \\(", Pattern.MULTILINE);
    private static final Pattern PACKAGE_DIR = Pattern.compile("set\\s+\"(\\w+_DIR)\"\\s+to\\s+a\\s+directory");
    private static final Pattern MISSING = Pattern.compile("Could NOT find \\w+ \\(missing:([\\w\\s]+)\\)");

    private static final Pattern VARIABLE = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern COMMAND = Pattern.compile("^\\s*(if|elseif|else|endif)\\s*\\((.*)\\)\\s*$", Pattern.CASE_INSENSITIVE);
    private static final Set<String> KEYWORDS = Set.of("ON", "OFF", "TRUE", "FALSE", "YES", "NO", "Y", "N", "NOTFOUND", "IGNORE");

    private static final String ON = "ON";

    private CMakeConfigureOutput() {
    }

    /**
     * @param output         what cmake printed, both streams
     * @param sourceDir      the directory the paths of the errors are relative to
     * @param cacheVariables the variables cmake was given, which are not suggested again
     */
    public static Result read(String output, File sourceDir, Map<String, String> cacheVariables) {
        Map<String, Suggestion> suggestions = new LinkedHashMap<>();

        File file = null;
        int line = 0;
        Matcher errorAt = ERROR_AT.matcher(output);
        if (errorAt.find()) {
            File errorFile = new File(errorAt.group(1));
            file = errorFile.isAbsolute() ? errorFile : new File(sourceDir, errorAt.group(1));
            line = Integer.parseInt(errorAt.group(2));
            // an error raised in a module of CMake itself, the find_package of a missing package, says nothing of the project
            if (FileUtil.isAncestor(sourceDir, file, false)) {
                for (String name : guardingVariables(readLines(file), line)) {
                    suggestions.putIfAbsent(name, new Suggestion(name, ON));
                }
            }
        }

        // the paths of a message are wrapped across lines
        String flat = output.replaceAll("\\s+", " ");
        Matcher packageDir = PACKAGE_DIR.matcher(flat);
        while (packageDir.find()) {
            suggestions.putIfAbsent(packageDir.group(1), new Suggestion(packageDir.group(1), ""));
        }
        Matcher missing = MISSING.matcher(flat);
        while (missing.find()) {
            for (String name : missing.group(1).trim().split("\\s+")) {
                if (VARIABLE.matcher(name).matches()) {
                    suggestions.putIfAbsent(name, new Suggestion(name, ""));
                }
            }
        }

        List<Suggestion> result = new ArrayList<>();
        for (Suggestion suggestion : suggestions.values()) {
            String given = cacheVariables.get(suggestion.name());
            if (given == null || given.isEmpty()) {
                result.add(suggestion);
            }
        }
        return new Result(file, line, result);
    }

    /**
     * The variables which would take the code at {@code line} (1-based) out of the branch it is in: the conditions of the
     * chain above an {@code else()}, or the {@code A} of an {@code if(NOT A)}. Conditions other than a lone variable, and
     * commands over several lines, are left alone.
     */
    static List<String> guardingVariables(List<String> lines, int line) {
        List<String> chain = new ArrayList<>();
        Boolean inElse = null;
        int depth = 0;
        for (int i = Math.min(line, lines.size()) - 2; i >= 0; i--) {
            Matcher matcher = COMMAND.matcher(stripComment(lines.get(i)));
            if (!matcher.matches()) {
                continue;
            }
            String command = matcher.group(1).toLowerCase(Locale.ROOT);
            String condition = matcher.group(2).trim();
            switch (command) {
                case "endif" -> depth++;
                case "if", "elseif", "else" -> {
                    if (depth > 0) {
                        if (command.equals("if")) {
                            depth--;
                        }
                        continue;
                    }
                    if (inElse == null) {
                        // the branch the line is in
                        if (command.equals("else")) {
                            inElse = true;
                        }
                        else {
                            inElse = false;
                            String negated = negatedVariable(condition);
                            if (negated != null) {
                                chain.add(negated);
                            }
                        }
                    }
                    else if (inElse && isVariable(condition)) {
                        chain.add(0, condition);
                    }
                    if (command.equals("if")) {
                        return chain;
                    }
                }
                default -> {
                }
            }
        }
        return List.of();
    }

    @Nullable
    private static String negatedVariable(String condition) {
        String[] parts = condition.split("\\s+");
        if (parts.length == 2 && parts[0].equalsIgnoreCase("NOT") && isVariable(parts[1])) {
            return parts[1];
        }
        return null;
    }

    private static boolean isVariable(String condition) {
        return VARIABLE.matcher(condition).matches() && !KEYWORDS.contains(condition.toUpperCase(Locale.ROOT));
    }

    private static List<String> readLines(File file) {
        try {
            return Files.readAllLines(file.toPath());
        }
        catch (IOException e) {
            return List.of();
        }
    }

    private static String stripComment(String line) {
        int hash = line.indexOf('#');
        return hash < 0 ? line : line.substring(0, hash);
    }
}
