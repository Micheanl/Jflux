package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.util.ArrayList;
import java.util.List;

import static io.jflux.core.Weaver.require;

record Comparison(int constant, Opcode jump, int next) {
    static Change plan(List<Instruction> source, List<Instruction> template, int marker, int argument) {
        var before = read(template, 0, argument);
        var after = read(template, before.next, argument);
        require(after.next == marker && marker == template.size() - 2 && template.getLast().opcode() == Opcode.RETURN,
                "Expected when(before, after)");
        int site = before.locate(source, argument);
        var branch = (BranchInstruction) source.get(site);
        var replacement = new ArrayList<Instruction>();
        if (after.constant != 0) replacement.add(template.get(before.next + 1));
        replacement.add(BranchInstruction.of(after.jump, branch.target()));
        return new Change(before.constant == 0 ? site : site - 1, site + 1, replacement);
    }

    private static Comparison read(List<Instruction> template, int index, int argument) {
        require(index < template.size() && isArgument(template.get(index), argument),
                "Expected comparison of the int parameter");
        index++;
        int value = 0;
        if (index < template.size() && template.get(index) instanceof ConstantInstruction c
                && c.constantValue() instanceof Integer number) {
            value = number;
            index++;
        }
        require(index + 3 < template.size(), "Incomplete comparison");
        var jump = template.get(index).opcode();
        boolean supported = switch (jump) {
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE -> value == 0;
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE -> value != 0;
            default -> false;
        };
        require(supported && template.get(index + 1).opcode() == Opcode.ICONST_1
                && template.get(index + 2).opcode() == Opcode.GOTO
                && template.get(index + 3).opcode() == Opcode.ICONST_0, "Expected one integer comparison");
        return new Comparison(value, jump, index + 4);
    }

    private int locate(List<Instruction> source, int argument) {
        int site = -1;
        int width = constant == 0 ? 1 : 2;
        for (int i = 0; i < source.size(); i++) {
            if (!(source.get(i) instanceof BranchInstruction branch)) continue;
            if (branch.opcode() == Opcode.GOTO && site >= 0) continue;
            require(site < 0 && branch.opcode() == jump, "Unexpected branch");
            require(i >= width && isArgument(source.get(i - width), argument), "Unexpected comparison operand");
            require(constant == 0 || source.get(i - 1) instanceof ConstantInstruction c
                    && Integer.valueOf(constant).equals(c.constantValue()), "Unexpected comparison constant");
            site = i;
        }
        require(site >= 0, "No matching comparison");
        return site;
    }

    private static boolean isArgument(Instruction op, int argument) {
        return op instanceof LoadInstruction load && load.slot() == argument && load.typeKind() == TypeKind.INT;
    }
}
