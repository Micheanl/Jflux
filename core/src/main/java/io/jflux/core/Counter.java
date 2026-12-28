package io.jflux.core;

import java.lang.classfile.Instruction;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LoadInstruction;

import static io.jflux.core.Weaver.require;

final class Counter {
    private LoadInstruction binding;

    static boolean isIndex(Instruction op) {
        return op instanceof InvokeInstruction call && op.opcode() == Opcode.INVOKESTATIC
                && call.owner().matches(Weaver.MARKERS) && call.name().equalsString("index")
                && call.type().equalsString("()I");
    }

    boolean bind(Body body, int position) {
        if (!(body.ops.get(position) instanceof LoadInstruction load) || load.typeKind() != TypeKind.INT
                || !body.isCounter(load.slot(), position)) return false;
        if (binding == null) binding = load;
        return binding.slot() == load.slot();
    }

    Instruction substitute(Instruction op) {
        if (!isIndex(op)) return op;
        require(binding != null, "index() must also occur in the original pattern");
        return binding;
    }
}
