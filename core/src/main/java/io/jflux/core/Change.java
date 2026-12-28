package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.util.List;

record Change(int start, int end, List<Instruction> replacement) {
    Change {
        replacement = List.copyOf(replacement);
    }

    CodeTransform transform() {
        return CodeTransform.ofStateful(() -> new CodeTransform() {
            private int index;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                if (!(element instanceof Instruction)) {
                    out.with(element);
                    return;
                }
                if (index == start) replacement.forEach(out::with);
                if (index < start || index >= end) out.with(element);
                index++;
            }
        });
    }
}
