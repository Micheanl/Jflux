package io.jflux.core;

import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.attribute.StackMapFrameInfo.ObjectVerificationTypeInfo;
import java.lang.classfile.attribute.StackMapFrameInfo.SimpleVerificationTypeInfo;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.constant.ClassDesc;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;

import static io.jflux.core.Weaver.require;
import static java.lang.constant.ConstantDescs.*;

record Fragment(Body body, int start, List<Instruction> ops) {
    private record Edge(Integer key, int target) {}

    private int offset(Label label) {
        return body.position(label) - start;
    }

    private List<Edge> edges(Instruction op) {
        return switch (op) {
            case BranchInstruction jump -> List.of(new Edge(null, offset(jump.target())));
            case TableSwitchInstruction table -> cases(table.defaultTarget(), table.cases());
            case LookupSwitchInstruction table -> cases(table.defaultTarget(), table.cases());
            default -> List.of();
        };
    }

    private List<Edge> cases(Label fallback, List<SwitchCase> cases) {
        var result = new ArrayList<Edge>(cases.size() + 1);
        result.add(new Edge(null, offset(fallback)));
        for (var entry : cases) result.add(new Edge(entry.caseValue(), offset(entry.target())));
        return result;
    }

    boolean matches(Body source, int from, Counter counter) {
        if (!Expression.matches(ops, source, from, counter)) return false;
        var actual = new Fragment(source, from, source.ops.subList(from, from + ops.size()));
        for (int i = 0; i < ops.size(); i++) {
            var expected = edges(ops.get(i));
            if (!expected.isEmpty() && !expected.equals(actual.edges(actual.ops.get(i)))) return false;
        }
        return true;
    }

    ClassDesc evaluate(Expression expression, ClassDesc input, ClassDesc expected) {
        var pending = new HashMap<Integer, List<ClassDesc>>();
        List<ClassDesc> stack = new ArrayList<>();
        if (input != null) stack.add(input);
        for (int i = 0; i < ops.size(); i++) {
            stack = merge(i, stack, pending.remove(i));
            require(stack != null, "Unreachable expression instruction");
            var op = ops.get(i);
            var jumps = edges(op);
            if (jumps.isEmpty()) {
                if (op.opcode() == Opcode.ACONST_NULL) stack.add(null);
                else expression.step(stack, op, input != null);
                continue;
            }
            int consumed = switch (op.opcode()) {
                case GOTO, GOTO_W -> 0;
                case IF_ICMPEQ, IF_ICMPNE, IF_ICMPLT, IF_ICMPGE, IF_ICMPGT, IF_ICMPLE,
                     IF_ACMPEQ, IF_ACMPNE -> 2;
                case IFEQ, IFNE, IFLT, IFGE, IFGT, IFLE, IFNULL, IFNONNULL, TABLESWITCH, LOOKUPSWITCH -> 1;
                default -> throw new IllegalArgumentException("Unsupported branch " + op.opcode());
            };
            require(stack.size() >= consumed, "Branch consumes a value outside the selection");
            for (int n = 0; n < consumed; n++) stack.removeLast();
            for (var edge : jumps) {
                require(edge.target > i && edge.target <= ops.size(), "Branch leaves the expression or loops");
                pending.merge(edge.target, new ArrayList<>(stack), (a, b) -> merge(edge.target, a, b));
            }
            if (consumed == 0 || !(op instanceof BranchInstruction)) stack = null;
        }
        stack = merge(ops.size(), stack, pending.remove(ops.size()));
        require(stack != null && stack.size() == 1, "Expected one value on every path");
        var result = stack.getFirst();
        if (result == null) return CD_Object;
        if (result.equals(CD_int) && TypeKind.from(expected).asLoadable() == TypeKind.INT
                && (input == null || expected.equals(body.returnType))) return expected;
        return result;
    }

    private boolean hasBackEdge() {
        boolean loop = false;
        for (int i = 0; i < ops.size(); i++) {
            for (var edge : edges(ops.get(i))) {
                require(edge.target >= 0 && edge.target <= ops.size(), "Branch leaves the selection");
                if (edge.target <= i) loop = true;
            }
        }
        return loop;
    }

    record Loop(ClassDesc result, Map<Integer, ClassDesc> locals) {}

    Loop loop(ClassDesc expected) {
        if (!hasBackEdge()) return null;
        for (var op : ops) {
            switch (op.opcode().kind()) {
                case LOAD, STORE, INCREMENT, BRANCH, TABLE_SWITCH, LOOKUP_SWITCH, CONSTANT,
                     FIELD_ACCESS, ARRAY_LOAD, ARRAY_STORE, STACK, CONVERT, OPERATOR, TYPE_CHECK -> {}
                case INVOKE -> require(op.opcode() != Opcode.INVOKESPECIAL, "Cannot select special calls");
                default -> throw new IllegalArgumentException("Unsupported loop instruction: " + op.opcode());
            }
        }
        int exit = start + ops.size();
        var frame = StackProbe.frames(body.method, Set.of(exit)).get(exit);
        var locals = new LinkedHashMap<Integer, ClassDesc>();
        int slot = 0;
        for (var local : frame.locals()) {
            if (local == SimpleVerificationTypeInfo.TOP || local == SimpleVerificationTypeInfo.UNINITIALIZED_THIS) {
                slot++;
                continue;
            }
            var kind = StackProbe.kind(local);
            if (slot >= body.firstLocal) {
                locals.put(slot, local instanceof ObjectVerificationTypeInfo ref ? ref.classSymbol() : kind.upperBound());
            }
            slot += kind.slotSize();
        }
        var stack = frame.stack();
        require(stack.size() == 1, "Expected one value after the loop");
        var value = stack.getFirst();
        require(StackProbe.kind(value) == TypeKind.from(expected).asLoadable(), "Loop result type mismatch");
        return new Loop(value instanceof ObjectVerificationTypeInfo ref ? ref.classSymbol() : expected, locals);
    }

    private List<ClassDesc> merge(int join, List<ClassDesc> left, List<ClassDesc> right) {
        if (left == null) return right;
        if (right == null) return left;
        require(left.size() == right.size(), "Unequal stack heights at expression join");
        for (int i = 0; i < left.size(); i++) {
            var a = left.get(i);
            var b = right.get(i);
            if (Objects.equals(a, b)) continue;
            if (a == null || b == null) {
                var other = a == null ? b : a;
                require(!other.isPrimitive(), "Cannot merge null with a primitive");
                left.set(i, other);
            } else if (!a.isPrimitive() && !b.isPrimitive()) {
                left.set(i, body.mergedReference(start + join, i));
            } else {
                require(TypeKind.from(a).asLoadable() == TypeKind.INT && TypeKind.from(b).asLoadable() == TypeKind.INT,
                        "Incompatible values at expression join");
                left.set(i, CD_int);
            }
        }
        return left;
    }

    void emit(CodeBuilder out, Counter counter) {
        Map<Integer, Label> labels = new HashMap<>();
        for (int i = 0; i < ops.size(); i++) {
            if (labels.containsKey(i)) out.labelBinding(labels.get(i));
            var op = counter.substitute(ops.get(i));
            out.with(redirect(op, label -> labels.computeIfAbsent(offset(label), k -> out.newLabel())));
        }
        if (labels.containsKey(ops.size())) out.labelBinding(labels.get(ops.size()));
    }

    static Instruction redirect(Instruction op, UnaryOperator<Label> map) {
        return switch (op) {
            case BranchInstruction jump -> BranchInstruction.of(jump.opcode(), map.apply(jump.target()));
            case TableSwitchInstruction table -> TableSwitchInstruction.of(table.lowValue(), table.highValue(),
                    map.apply(table.defaultTarget()), redirectCases(table.cases(), map));
            case LookupSwitchInstruction table -> LookupSwitchInstruction.of(map.apply(table.defaultTarget()),
                    redirectCases(table.cases(), map));
            default -> op;
        };
    }

    private static List<SwitchCase> redirectCases(List<SwitchCase> cases, UnaryOperator<Label> map) {
        return cases.stream().map(c -> SwitchCase.of(c.caseValue(), map.apply(c.target()))).toList();
    }

    static final class Exit {
        private final Body body;
        private final int end;
        private Label join;
        private int header = -1;
        private Label entry;

        Exit(Body body, int end) {
            this.body = body;
            this.end = end;
        }

        void header(int position, Label entry) {
            this.header = position;
            this.entry = entry;
        }

        void copy(CodeBuilder out, Instruction op, int position) {
            out.with(redirect(op, target -> {
                int destination = body.position(target);
                if (destination == header) return entry;
                if (destination != end) return target;
                if (join == null) join = out.newLabel();
                return join;
            }));
            if (position + 1 == end && join != null) out.labelBinding(join);
        }
    }
}
