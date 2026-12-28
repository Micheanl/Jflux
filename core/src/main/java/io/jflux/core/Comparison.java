package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static io.jflux.core.Weaver.require;
import static java.lang.constant.ConstantDescs.CD_boolean;

record Comparison(List<Instruction> operands, Opcode jump) {
    static Change plan(List<Instruction> source, List<Instruction> template, int marker,
                       Map<Integer, ClassDesc> parameters) {
        require(marker >= 2 && marker == template.size() - 2 && template.getLast().opcode() == Opcode.RETURN,
                "Expected when(before, after)");
        int split = 1;
        for (int i = 0; i + 2 < marker; i++) {
            if (template.get(i).opcode() == Opcode.GOTO) {
                split = i + 2;
                break;
            }
        }
        var before = read(template.subList(0, split), parameters);
        var after = read(template.subList(split, marker), parameters);
        int site = before.locate(source);
        var branch = (BranchInstruction) source.get(site);
        var replacement = new ArrayList<>(after.operands);
        replacement.add(BranchInstruction.of(after.jump, branch.target()));
        return new Change(site - before.operands.size(), site + 1, replacement);
    }

    private static Comparison read(List<Instruction> code, Map<Integer, ClassDesc> parameters) {
        if (code.size() == 1 && code.getFirst() instanceof LoadInstruction load
                && CD_boolean.equals(parameters.get(load.slot())) && load.typeKind() == TypeKind.INT) {
            return new Comparison(code, Opcode.IFEQ);
        }
        int end = code.size() - 4;
        require(end > 0 && code.get(end + 1).opcode() == Opcode.ICONST_1
                && code.get(end + 2).opcode() == Opcode.GOTO && code.get(end + 3).opcode() == Opcode.ICONST_0,
                "Expected a boolean parameter or a single comparison");
        var jump = code.get(end).opcode();
        int arity = switch (jump) {
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE, IFNULL, IFNONNULL -> 1;
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE,
                 IF_ACMPEQ, IF_ACMPNE -> 2;
            default -> throw new IllegalArgumentException("Unexpected comparison jump " + jump);
        };
        var operands = code.subList(0, end);
        int depth = 0;
        for (var op : operands) {
            if (op instanceof LoadInstruction load) {
                var type = parameters.get(load.slot());
                require(type != null && TypeKind.from(type).asLoadable() == load.typeKind(),
                        "Expected a method parameter");
                depth++;
            } else if (op instanceof ConstantInstruction literal
                    && (literal.constantValue() instanceof Number || literal.constantValue() instanceof String)) {
                depth++;
            } else {
                switch (op.opcode()) {
                    case I2L, I2F, I2D, L2F, L2D, F2D -> require(depth > 0, "Missing comparison operand");
                    case LCMP, FCMPL, FCMPG, DCMPL, DCMPG -> {
                        require(depth == 2, "Expected two comparison operands");
                        depth--;
                    }
                    default -> throw new IllegalArgumentException("Unsupported comparison operand " + op.opcode());
                }
            }
        }
        require(depth == arity, "Unexpected comparison operands");
        return new Comparison(operands, jump);
    }

    private int locate(List<Instruction> source) {
        int site = -1;
        for (int i = 0; i < source.size(); i++) {
            if (!(source.get(i) instanceof BranchInstruction branch)) continue;
            if (branch.opcode() == Opcode.GOTO && site >= 0) continue;
            require(site < 0 && branch.opcode() == jump, "Unexpected branch");
            int start = i - operands.size();
            require(start >= 0, "Incomplete comparison");
            for (int j = 0; j < operands.size(); j++) {
                require(matches(operands.get(j), source.get(start + j)), "Unexpected comparison operand");
            }
            site = i;
        }
        require(site >= 0, "No matching comparison");
        return site;
    }

    private static boolean matches(Instruction expected, Instruction actual) {
        if (expected instanceof LoadInstruction a) {
            return actual instanceof LoadInstruction b && a.slot() == b.slot() && a.typeKind() == b.typeKind();
        }
        if (expected instanceof ConstantInstruction a) {
            return actual instanceof ConstantInstruction b && a.constantValue().equals(b.constantValue());
        }
        return expected.opcode() == actual.opcode();
    }
}
