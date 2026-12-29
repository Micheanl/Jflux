package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.IncrementInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.constant.ConstantDesc;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.jflux.core.Weaver.require;
import static java.lang.constant.ConstantDescs.CD_String;

record ConstantSite(ConstantDesc value, String suffix, int line, int position) {
    record Sites(List<ConstantSite> hits, boolean stringSwitch) {}

    static Sites find(MethodModel method, Set<ConstantDesc> values) {
        var hits = new ArrayList<ConstantSite>();
        var loads = new HashMap<ConstantDesc, Integer>();
        var increments = new HashMap<ConstantDesc, Integer>();
        var cases = new HashMap<ConstantDesc, Integer>();
        int position = -1;
        int line = -1;
        boolean hash = false;
        boolean stringSwitch = false;
        for (var element : method.code().orElseThrow()) {
            if (element instanceof LineNumber number) line = number.line();
            if (!(element instanceof Instruction op)) continue;
            position++;
            if (op instanceof ConstantInstruction load && values.contains(load.constantValue())) {
                var value = load.constantValue();
                hits.add(new ConstantSite(value, String.valueOf(loads.merge(value, 1, Integer::sum)), line, position));
            } else if (op instanceof IncrementInstruction inc && values.contains(inc.constant())) {
                hits.add(new ConstantSite(inc.constant(), "inc" + increments.merge(inc.constant(), 1, Integer::sum),
                        line, position));
            } else if (op instanceof TableSwitchInstruction || op instanceof LookupSwitchInstruction) {
                if (hash) stringSwitch = true;
                for (var entry : branches(op)) {
                    int key = entry.caseValue();
                    if (values.contains(key)) {
                        hits.add(new ConstantSite(key, "case" + cases.merge(key, 1, Integer::sum), line, position));
                    }
                }
            }
            hash = op instanceof InvokeInstruction call && call.name().equalsString("hashCode")
                    && call.owner().matches(CD_String);
        }
        return new Sites(hits, stringSwitch);
    }

    void checkRange(MethodModel method, ConstantDesc after) {
        if (!(after instanceof Integer n) || !Character.isDigit(suffix.charAt(0)) || n == 0 || n == 1) return;
        var body = new Body(method);
        int next = position + 1;
        for (int remaining = body.ops.size(); remaining > 0 && next < body.ops.size(); remaining--) {
            var op = body.ops.get(next);
            if (op instanceof BranchInstruction jump && (op.opcode() == Opcode.GOTO || op.opcode() == Opcode.GOTO_W)) {
                next = body.position(jump.target());
                continue;
            }
            String type = switch (op.opcode()) {
                case IRETURN -> body.returnType.descriptorString();
                case PUTFIELD, PUTSTATIC -> ((FieldInstruction) op).type().stringValue();
                case BASTORE -> "B";
                case SASTORE -> "S";
                case CASTORE -> "C";
                default -> "I";
            };
            boolean valid = switch (type) {
                case "B" -> n == (byte) (int) n;
                case "C" -> n == (char) (int) n;
                case "S" -> n == (short) (int) n;
                case "Z" -> false;
                default -> true;
            };
            require(valid, "Constant " + n + " does not fit " + type + " in " + method.methodName());
            return;
        }
    }

    private static List<SwitchCase> branches(Instruction op) {
        if (op instanceof LookupSwitchInstruction lookup) return lookup.cases();
        var table = (TableSwitchInstruction) op;
        return table.cases().stream().filter(c -> !c.target().equals(table.defaultTarget())).toList();
    }

    static void replace(CodeBuilder out, Instruction op, Map<ConstantDesc, ConstantDesc> changes) {
        if (op instanceof ConstantInstruction load) {
            out.loadConstant(changes.get(load.constantValue()));
        } else if (op instanceof IncrementInstruction inc) {
            int value = (int) changes.get(inc.constant());
            if (value >= Short.MIN_VALUE && value <= Short.MAX_VALUE) out.iinc(inc.slot(), value);
            else out.iload(inc.slot()).loadConstant(value).iadd().istore(inc.slot());
        } else {
            Label fallback = op instanceof LookupSwitchInstruction lookup ? lookup.defaultTarget()
                    : ((TableSwitchInstruction) op).defaultTarget();
            var targets = new ArrayList<SwitchCase>();
            var keys = new HashSet<Integer>();
            for (var entry : branches(op)) {
                int key = (int) changes.getOrDefault(entry.caseValue(), entry.caseValue());
                require(keys.add(key), "Duplicate switch key " + key);
                targets.add(SwitchCase.of(key, entry.target()));
            }
            targets.sort(Comparator.comparingInt(SwitchCase::caseValue));
            long span = (long) targets.getLast().caseValue() - targets.getFirst().caseValue() + 1;
            if (span < 2L * targets.size()) out.tableswitch(fallback, targets);
            else out.lookupswitch(fallback, targets);
        }
    }
}
