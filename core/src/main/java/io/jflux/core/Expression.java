package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.util.ArrayList;
import java.util.List;

import static io.jflux.core.Weaver.require;

final class Expression {
    private Expression() {}

    static Change plan(List<Instruction> source, List<Instruction> template, int marker, int argument, boolean local) {
        var pattern = template.subList(0, marker);
        validatePattern(pattern, argument);
        require(template.getLast().opcode() == Opcode.IRETURN, "Expected an int expression");
        var arithmetic = template.subList(marker + 1, template.size() - 1);
        validateArithmetic(arithmetic);

        var sites = new ArrayList<Integer>();
        for (int i = 0; i < source.size(); i++) {
            var op = source.get(i);
            require(!(op instanceof BranchInstruction), "Expected straight-line code");
            if (local && !(op instanceof StoreInstruction store && store.typeKind() == TypeKind.INT)) continue;
            if (i >= pattern.size() && matches(pattern, source, i - pattern.size())) sites.add(i);
        }
        require(sites.size() == 1, "Expected 1 site, found " + sites.size());
        int site = sites.getFirst();
        return new Change(site, site, arithmetic);
    }

    private static void validatePattern(List<Instruction> pattern, int argument) {
        var parameter = argument == 0 ? Opcode.ILOAD_0 : Opcode.ILOAD_1;
        require(pattern.stream().anyMatch(op -> op.opcode() == parameter), "Expected an explicit int source");
        for (var op : pattern) {
            if (op instanceof InvokeInstruction call) {
                require((call.opcode() == Opcode.INVOKESTATIC || call.opcode() == Opcode.INVOKEVIRTUAL)
                        && call.type().equalsString(Weaver.INT_METHOD), "Expected int call");
            } else {
                require(integer(op) || op.opcode() == parameter || op.opcode() == Opcode.ALOAD_0
                        || arithmetic(op), "Unsupported expression: " + op.opcode());
            }
        }
    }

    private static boolean matches(List<Instruction> pattern, List<Instruction> source, int start) {
        for (int i = 0; i < pattern.size(); i++) {
            var expected = pattern.get(i);
            var actual = source.get(start + i);
            if (expected instanceof ConstantInstruction constant) {
                if (!(actual instanceof ConstantInstruction other)
                        || !constant.constantValue().equals(other.constantValue())) return false;
            } else if (expected.opcode() != actual.opcode()) {
                return false;
            } else if (expected instanceof InvokeInstruction call) {
                var other = (InvokeInstruction) actual;
                if (!call.owner().asSymbol().equals(other.owner().asSymbol())
                        || !call.name().equalsString(other.name().stringValue())
                        || !call.type().equalsString(other.type().stringValue())
                        || call.isInterface() != other.isInterface()) return false;
            }
        }
        return true;
    }

    private static void validateArithmetic(List<Instruction> tail) {
        int depth = 1;
        for (var op : tail) {
            if (integer(op)) {
                depth++;
            } else {
                require(arithmetic(op) && depth >= 2, "Expected integer arithmetic after the marker");
                depth--;
            }
        }
        require(!tail.isEmpty() && depth == 1, "Expected one adjusted int result");
    }

    private static boolean integer(Instruction op) {
        return op instanceof ConstantInstruction constant && constant.constantValue() instanceof Integer;
    }

    private static boolean arithmetic(Instruction op) {
        return switch (op.opcode()) {
            case IADD, ISUB, IMUL -> true;
            default -> false;
        };
    }
}
