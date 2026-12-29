package io.jflux.cli;

import io.jflux.core.Constants.Candidate;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

record Review(String input, String template) {
    void print(PrintStream out, List<Candidate> candidates) {
        out.println("input " + input);
        out.println("template " + template);
        out.println("# Change ? to + only at verified uses. Other rows are ignored.");
        for (var c : candidates) {
            String row = c.field() + " " + c.site() + " " + c.evidence() + " line=" + c.line()
                    + " op=" + c.instruction();
            if (row.chars().anyMatch(Character::isISOControl) || row.split(" ").length != 5) {
                throw new IllegalArgumentException("Unsupported character in class or member name");
            }
            out.println((c.evidence().equals("string-switch") ? "! " : "? ") + row);
        }
    }

    List<Candidate> read(Path path) throws IOException {
        var lines = Files.readAllLines(path);
        if (lines.size() < 2 || !lines.getFirst().equals("input " + input)) {
            throw new IllegalArgumentException("Review does not match input SHA-256");
        }
        if (!lines.get(1).equals("template " + template)) {
            throw new IllegalArgumentException("Review does not match template SHA-256");
        }
        var selected = new ArrayList<Candidate>();
        for (int i = 2; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("? ") || line.startsWith("! ")) continue;
            var parts = line.split("\\s+");
            if (parts.length != 6 || !parts[0].equals("+") || !parts[4].startsWith("line=")
                    || !parts[5].startsWith("op=")) {
                throw new IllegalArgumentException("Invalid review row " + (i + 1));
            }
            selected.add(new Candidate(parts[1], parts[2], parts[3], Integer.parseInt(parts[4].substring(5)),
                    Integer.parseInt(parts[5].substring(3))));
        }
        if (selected.isEmpty()) throw new IllegalArgumentException("No reviewed uses selected");
        return selected;
    }
}
