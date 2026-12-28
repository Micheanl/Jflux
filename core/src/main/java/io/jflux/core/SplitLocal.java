package io.jflux.core;

import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.util.ArrayList;
import java.util.List;

final class SplitLocal {
    private SplitLocal() {}

    static List<Change> plan(Body source, Fragment selection, Fragment tail, TypeKind kind) {
        var pattern = selection.ops();
        int condition = -1;
        int jump = -1;
        for (int i = 0; i < pattern.size(); i++) {
            var op = pattern.get(i);
            if (op.opcode() == Opcode.TABLESWITCH || op.opcode() == Opcode.LOOKUPSWITCH) return List.of();
            if (!(op instanceof BranchInstruction branch)) continue;
            int target = selection.body().position(branch.target()) - selection.start();
            if (condition < 0 && op.opcode() != Opcode.GOTO && op.opcode() != Opcode.GOTO_W) {
                condition = i;
                jump = target - 1;
            } else if (i != jump || op.opcode() != Opcode.GOTO || target != pattern.size()) {
                return List.of();
            }
        }
        if (condition < 0 || jump <= condition + 1 || jump + 1 >= pattern.size()
                || pattern.get(jump).opcode() != Opcode.GOTO) return List.of();

        var first = pattern.subList(0, jump);
        var second = pattern.subList(jump + 1, pattern.size());
        var sites = new ArrayList<Change>();
        var ops = source.ops;
        for (int start = 0; start + pattern.size() + 2 < ops.size(); start++) {
            int left = start + jump;
            int join = start + pattern.size() + 2;
            if (!(ops.get(left) instanceof StoreInstruction a) || a.typeKind() != kind || a.slot() < source.firstLocal
                    || !(ops.get(join - 1) instanceof StoreInstruction b) || b.typeKind() != kind || b.slot() != a.slot()
                    || !(ops.get(join) instanceof LoadInstruction read) || read.typeKind() != kind || read.slot() != a.slot()
                    || !(ops.get(left + 1) instanceof BranchInstruction go) || go.opcode() != Opcode.GOTO
                    || source.position(go.target()) != join) continue;

            var counter = new Counter();
            if (!Expression.matches(first, source, start, counter)
                    || !Expression.matches(second, source, left + 2, counter)) continue;
            var branch = (BranchInstruction) ops.get(start + condition);
            if (source.position(branch.target()) != left + 2 || !source.singleEntry(start, join + 1)) continue;
            sites.add(new Change(start, join, false, stack -> (out, op, index) -> {
                if (index == left || index == join - 1) tail.emit(out, counter);
                out.with(op);
            }));
        }
        return sites;
    }
}
