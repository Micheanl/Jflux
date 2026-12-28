package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.BranchInstruction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static io.jflux.core.Weaver.require;
import static java.lang.constant.ConstantDescs.CD_boolean;

record Comparison(List<Test> tests, int length) {
    private static final int TRUE = -1;
    private static final int FALSE = -2;

    private record Test(int offset, List<Instruction> operands, Opcode jump, int target) {}

    private record Site(int start, Counter counter) {}

    static Change plan(Body source, Body template, int start, int marker, Expression expression) {
        int split = split(template, start, marker, expression);
        var before = read(template, start, split, expression);
        var after = read(template, split, marker, expression);
        var match = before.locate(source);
        int site = match.start;
        int end = site + before.length;
        var last = (BranchInstruction) source.ops.get(end - 1);
        boolean loop = source.position(last.target()) <= site;
        return Change.simple(site, end, false, out -> after.emit(out, last.target(), loop, match.counter));
    }

    private static int split(Body template, int start, int marker, Expression expression) {
        for (int i = start; i + 2 < marker; i++) {
            if (template.ops.get(i).opcode() == Opcode.GOTO) return i + 2;
        }
        return expression.booleanEnd(template.ops, start, marker);
    }

    private static Comparison read(Body body, int start, int end, Expression expression) {
        var ops = body.ops;
        if (end - start < 4 || ops.get(end - 2).opcode() != Opcode.GOTO) {
            var value = ops.subList(start, end);
            require(expression.operands(value, null).equals(List.of(CD_boolean)), "Expected boolean operand");
            return new Comparison(List.of(new Test(0, value, Opcode.IFEQ, FALSE)), value.size() + 1);
        }
        int yes = end - 3;
        require(ops.get(yes).opcode() == Opcode.ICONST_1 && ops.get(end - 1).opcode() == Opcode.ICONST_0
                && body.position(((BranchInstruction) ops.get(end - 2)).target()) == end,
                "Expected a boolean expression");
        var tests = new ArrayList<Test>();
        int first = start;
        for (int i = start; i < yes; i++) {
            if (!(ops.get(i) instanceof BranchInstruction branch)) continue;
            var operands = ops.subList(first, i);
            validate(operands, branch.opcode(), expression);
            int dest = body.position(branch.target());
            require(dest > i && (dest <= yes || dest == end - 1), "Invalid short-circuit target");
            int target = dest == yes ? TRUE : dest == end - 1 ? FALSE : dest - start;
            tests.add(new Test(first - start, operands, branch.opcode(), target));
            first = i + 1;
        }
        require(first == yes && !tests.isEmpty() && tests.getLast().target == FALSE, "Expected a final comparison");
        for (var test : tests) {
            require(test.target < 0 || tests.stream().anyMatch(t -> t.offset == test.target),
                    "Jump into a comparison operand");
        }
        return new Comparison(tests, yes - start);
    }

    private static void validate(List<Instruction> operands, Opcode jump, Expression expression) {
        int count = switch (jump) {
            case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE, IFNULL, IFNONNULL -> 1;
            case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE,
                 IF_ACMPEQ, IF_ACMPNE -> 2;
            default -> throw new IllegalArgumentException("Unexpected boolean jump " + jump);
        };
        require(!operands.isEmpty(), "Missing comparison operands");
        require(expression.operands(operands, null).size() == count, "Unexpected comparison operands");
    }

    private Site locate(Body source) {
        Site site = null;
        for (int start = 0; start + length <= source.ops.size(); start++) {
            var counter = new Counter();
            if (!matches(source, start, counter)) continue;
            require(site == null, "Ambiguous condition");
            require(source.singleEntry(start, start + length)
                            && source.boundaries.subSet(start, false, start + length, false).isEmpty(),
                    "Condition has an external entrance or exception boundary");
            site = new Site(start, counter);
        }
        require(site != null, "No matching condition");
        return site;
    }

    private boolean matches(Body source, int start, Counter counter) {
        int end = start + length;
        if (!(source.ops.get(end - 1) instanceof BranchInstruction last)) return false;
        int taken = source.position(last.target());
        boolean loop = taken <= start;
        if (!loop && taken <= end) return false;
        if (!loop && isShortCircuitSuccess(source, taken)) return false;
        for (var test : tests) {
            int pos = start + test.offset;
            if (!Expression.matches(test.operands, source, pos, counter)) return false;
            if (!(source.ops.get(pos + test.operands.size()) instanceof BranchInstruction branch)) return false;
            boolean back = loop && test == tests.getLast();
            if (branch.opcode() != (back ? inverse(test.jump) : test.jump)) return false;
            int dest = switch (test.target) {
                case TRUE -> loop ? taken : end;
                case FALSE -> loop && !back ? end : taken;
                default -> start + test.target;
            };
            if (source.position(branch.target()) != dest) return false;
        }
        return true;
    }

    private static boolean isShortCircuitSuccess(Body body, int target) {
        return body.ops.get(target - 1) instanceof BranchInstruction previous
                && previous.opcode() != Opcode.GOTO && previous.opcode() != Opcode.GOTO_W
                && body.position(previous.target()) > target;
    }

    private void emit(CodeBuilder out, Label taken, boolean loop, Counter counter) {
        var labels = new HashMap<Integer, Label>();
        var fallthrough = out.newLabel();
        labels.put(loop ? TRUE : FALSE, taken);
        labels.put(loop ? FALSE : TRUE, fallthrough);
        for (var test : tests) {
            if (labels.containsKey(test.offset)) out.labelBinding(labels.get(test.offset));
            for (var op : test.operands) out.with(counter.substitute(op));
            if (loop && test == tests.getLast()) out.branch(inverse(test.jump), taken);
            else out.branch(test.jump, labels.computeIfAbsent(test.target, unused -> out.newLabel()));
        }
        out.labelBinding(fallthrough);
    }

    private static Opcode inverse(Opcode op) {
        return switch (op) {
            case IFEQ -> Opcode.IFNE;
            case IFNE -> Opcode.IFEQ;
            case IFLT -> Opcode.IFGE;
            case IFGE -> Opcode.IFLT;
            case IFGT -> Opcode.IFLE;
            case IFLE -> Opcode.IFGT;
            case IF_ICMPEQ -> Opcode.IF_ICMPNE;
            case IF_ICMPNE -> Opcode.IF_ICMPEQ;
            case IF_ICMPLT -> Opcode.IF_ICMPGE;
            case IF_ICMPGE -> Opcode.IF_ICMPLT;
            case IF_ICMPGT -> Opcode.IF_ICMPLE;
            case IF_ICMPLE -> Opcode.IF_ICMPGT;
            case IF_ACMPEQ -> Opcode.IF_ACMPNE;
            case IF_ACMPNE -> Opcode.IF_ACMPEQ;
            case IFNULL -> Opcode.IFNONNULL;
            case IFNONNULL -> Opcode.IFNULL;
            default -> throw new IllegalArgumentException("Not a conditional jump: " + op);
        };
    }
}
