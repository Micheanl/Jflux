package io.jflux.core;

import java.lang.classfile.Attributes;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeAnnotation;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.RuntimeInvisibleTypeAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleTypeAnnotationsAttribute;
import java.lang.classfile.instruction.ExceptionCatch;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import static io.jflux.core.Weaver.require;

record Change(int start, int end, boolean guarded, Function<List<TypeKind>, Action> bind) {
    interface Action {
        void accept(CodeBuilder out, Instruction op, int index);
        default void savePrefix(CodeBuilder out) {
            throw new IllegalStateException("Expected a guarded edit");
        }
        default void finish(CodeBuilder out) {}
    }

    static Change append(Body body, int start, int end, Consumer<CodeBuilder> emit) {
        return new Change(start, end, false, stack -> {
            var exit = new Fragment.Exit(body, end);
            return (out, op, index) -> {
                exit.copy(out, op, index);
                if (index + 1 == end) emit.accept(out);
            };
        });
    }

    static Change replace(int start, int end, Consumer<CodeBuilder> emit) {
        return new Change(start, end, false, stack -> (out, op, index) -> {
            if (index + 1 == end) emit.accept(out);
        });
    }

    static Change beforeStore(int start, int store, Consumer<CodeBuilder> emit) {
        return new Change(start, store + 1, false, stack -> (out, op, index) -> {
            if (index == store) emit.accept(out);
            out.with(op);
        });
    }

    private CodeTransform single() {
        return CodeTransform.ofStateful(() -> new CodeTransform() {
            private final Action action = bind.apply(List.of());
            private int index;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                if (element instanceof Instruction op) {
                    if (index >= start && index < end) action.accept(out, op, index);
                    else out.with(op);
                    index++;
                } else {
                    out.with(element);
                }
            }
        });
    }

    static CodeTransform combine(Body body, List<Change> edits) {
        if (edits.size() == 1 && !edits.getFirst().guarded) return edits.getFirst().single();
        var method = body.method;
        var sorted = edits.stream().sorted(Comparator.comparingInt(Change::start)).toList();
        var guardedSites = new HashSet<Integer>();
        int end = 0;
        for (var edit : sorted) {
            require(edit.start >= end, "Overlapping rules at instruction " + edit.start);
            end = edit.end;
            if (edit.guarded) guardedSites.add(edit.start);
        }
        var incoming = new Incoming(body, sorted, guardedSites);
        var transform = CodeTransform.ofStateful(() -> new CodeTransform() {
            private final List<ExceptionCatch> outer = new ArrayList<>();
            private final Map<Integer, Action> handlers = new LinkedHashMap<>();
            private final Incoming.Routes routes = incoming.new Routes();
            private Action active;
            private int instruction;
            private int next;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                if (!guardedSites.isEmpty() && element instanceof ExceptionCatch entry) {
                    outer.add(entry);
                } else if (element instanceof Instruction op) {
                    if (next == sorted.size()) {
                        routes.copy(out, op);
                        return;
                    }
                    var edit = sorted.get(next);
                    if (instruction == edit.start) {
                        active = edit.bind.apply(incoming.stack(edit.start));
                        if (edit.guarded) handlers.put(edit.start, active);
                    }
                    if (instruction < edit.start) routes.copy(out, op);
                    else active.accept(out, op, instruction);
                    if (++instruction == edit.end) next++;
                } else {
                    out.with(element);
                }
            }

            @Override
            public void atEnd(CodeBuilder out) {
                routes.emit(out, handlers);
                handlers.values().forEach(handler -> handler.finish(out));
                outer.forEach(out::with);
            }
        });
        return guardedSites.isEmpty() ? transform : preserveCatchAnnotations(transform, method);
    }

    private static CodeTransform preserveCatchAnnotations(CodeTransform transform, MethodModel method) {
        var code = method.code().orElseThrow();
        int original = code.exceptionHandlers().size();
        if (original == 0) return transform;
        var visible = code.findAttribute(Attributes.runtimeVisibleTypeAnnotations());
        var invisible = code.findAttribute(Attributes.runtimeInvisibleTypeAnnotations());
        if (visible.isEmpty() && invisible.isEmpty()) return transform;
        return transform.andThen(CodeTransform.ofStateful(() -> new CodeTransform() {
            private int count;

            @Override
            public void accept(CodeBuilder out, CodeElement element) {
                if (element instanceof RuntimeVisibleTypeAnnotationsAttribute
                        || element instanceof RuntimeInvisibleTypeAnnotationsAttribute) return;
                if (element instanceof ExceptionCatch) count++;
                out.with(element);
            }

            @Override
            public void atEnd(CodeBuilder out) {
                int shift = count - original;
                visible.ifPresent(a -> out.with(RuntimeVisibleTypeAnnotationsAttribute.of(
                        shiftCatches(a.annotations(), shift))));
                invisible.ifPresent(a -> out.with(RuntimeInvisibleTypeAnnotationsAttribute.of(
                        shiftCatches(a.annotations(), shift))));
            }
        }));
    }

    private static List<TypeAnnotation> shiftCatches(List<TypeAnnotation> annotations, int shift) {
        return annotations.stream().map(annotation -> {
            if (!(annotation.targetInfo() instanceof TypeAnnotation.CatchTarget target)) return annotation;
            var moved = TypeAnnotation.TargetInfo.ofExceptionParameter(target.exceptionTableIndex() + shift);
            return TypeAnnotation.of(moved, annotation.targetPath(), annotation.annotation());
        }).toList();
    }
}
