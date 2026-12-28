package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

import static io.jflux.core.Weaver.require;

record Change(int start, int end, boolean append, Consumer<CodeBuilder> emit) {
    static CodeTransform combine(List<Change> edits) {
        var sorted = edits.stream().sorted(Comparator.comparingInt(Change::start)).toList();
        for (int i = 1; i < sorted.size(); i++) {
            require(sorted.get(i - 1).end <= sorted.get(i).start,
                    "Overlapping rules at instruction " + sorted.get(i).start);
        }
        return CodeTransform.ofStateful(() -> new CodeTransform() {
            private int instruction;
            private int next;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                if (!(element instanceof Instruction) || next == sorted.size()) {
                    out.with(element);
                    return;
                }
                var edit = sorted.get(next);
                if (instruction < edit.start || edit.append) out.with(element);
                if (++instruction == edit.end) {
                    edit.emit.accept(out);
                    next++;
                }
            }
        });
    }
}
