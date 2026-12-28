package io.jflux.core;

import java.lang.classfile.Attributes;
import java.lang.classfile.CodeModel;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.attribute.StackMapFrameInfo.SimpleVerificationTypeInfo;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

final class Body {
    final MethodModel method;
    private final CodeModel code;
    final ClassDesc returnType;
    final List<Instruction> ops = new ArrayList<>();
    final List<ExceptionCatch> handlers;
    final TreeSet<Integer> boundaries = new TreeSet<>();
    final int firstLocal;
    final int maxLocals;
    private final Map<Label, Integer> positions = new HashMap<>();
    private final Map<Integer, List<Integer>> incoming = new HashMap<>();

    private final Map<Integer, List<Integer>> increments = new HashMap<>();

    Body(MethodModel method) {
        this.method = method;
        var type = method.methodTypeSymbol();
        int slot = method.flags().has(AccessFlag.STATIC) ? 0 : 1;
        for (int i = 0; i < type.parameterCount(); i++) slot += TypeKind.from(type.parameterType(i)).slotSize();
        firstLocal = slot;
        returnType = type.returnType();
        code = method.code().orElseThrow(() -> new IllegalArgumentException("Missing method body"));
        handlers = code.exceptionHandlers();
        maxLocals = ((CodeAttribute) code).maxLocals();
        for (var element : code) {
            if (element instanceof LabelTarget binding) positions.put(binding.label(), ops.size());
            if (element instanceof Instruction op) ops.add(op);
        }
        for (int i = 0; i < ops.size(); i++) {
            int from = i;
            switch (ops.get(i)) {
                case BranchInstruction branch -> edge(from, branch.target());
                case IncrementInstruction inc -> {
                    if (inc.slot() >= firstLocal && inc.constant() != 0) {
                        increments.computeIfAbsent(inc.slot(), unused -> new ArrayList<>()).add(i);
                    }
                }
                case LookupSwitchInstruction table -> {
                    edge(from, table.defaultTarget());
                    table.cases().forEach(c -> edge(from, c.target()));
                }
                case TableSwitchInstruction table -> {
                    edge(from, table.defaultTarget());
                    table.cases().forEach(c -> edge(from, c.target()));
                }
                default -> {}
            }
        }
        for (var handler : handlers) {
            boundaries.add(position(handler.tryStart()));
            boundaries.add(position(handler.tryEnd()));
            edge(-1, handler.handler());
        }
    }

    private void edge(int from, Label target) {
        incoming.computeIfAbsent(position(target), unused -> new ArrayList<>()).add(from);
    }

    int position(Label label) {
        return positions.get(label);
    }

    ClassDesc mergedReference(int join, int index) {
        var frames = code.findAttribute(Attributes.stackMapTable());
        if (frames.isPresent()) {
            for (var frame : frames.get().entries()) {
                if (position(frame.target()) == join && index < frame.stack().size()
                        && frame.stack().get(index) instanceof ObjectVerificationTypeInfo type) {
                    return type.classSymbol();
                }
            }
        }
        return ConstantDescs.CD_Object;
    }

    boolean acceptsStore(int position, ClassDesc value) {
        if (value.isPrimitive() || value.equals(ConstantDescs.CD_Object)) return true;
        return code.findAttribute(Attributes.stackMapTable()).stream()
                .flatMap(table -> table.entries().stream())
                .filter(frame -> position(frame.target()) == position && !frame.stack().isEmpty())
                .map(frame -> frame.stack().getLast())
                .anyMatch(top -> top == SimpleVerificationTypeInfo.NULL
                        || top instanceof ObjectVerificationTypeInfo ref && ref.classSymbol().equals(value));
    }

    boolean isCounter(int slot, int position) {
        var updates = increments.get(slot);
        if (updates == null) return false;
        for (var entry : incoming.entrySet()) {
            int head = entry.getKey();
            if (head > position) continue;
            for (int tail : entry.getValue()) {
                if (tail < position || !(ops.get(tail) instanceof BranchInstruction)) continue;
                for (int update : updates) {
                    if (head <= update && update <= tail) return true;
                }
            }
        }
        return false;
    }

    List<Integer> predecessors(int position) {
        return incoming.getOrDefault(position, List.of());
    }

    boolean singleEntry(int start, int end) {
        for (int i = start + 1; i < end; i++) {
            for (int from : predecessors(i)) {
                if (from < start || from >= end) return false;
            }
        }
        return true;
    }
}
