package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.function.Consumer;

import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static java.lang.constant.ConstantDescs.CD_int;
import static org.junit.jupiter.api.Assertions.*;

class ProtectionTest {
    private static final ClassDesc MATH = ClassDesc.of("java.lang.Math");
    private static final ClassDesc ARITHMETIC = ClassDesc.of("java.lang.ArithmeticException");
    private static final MethodTypeDesc ABS = MethodTypeDesc.of(CD_int, CD_int);
    private static final MethodTypeDesc RUN = MethodTypeDesc.ofDescriptor("(III[I)I");

    static class Target {}

    @Patch(Target.class)
    static class Plain {
        static int run(int x, int divisor, int tail, int[] audit) {
            return match(Math.abs(x) / divisor) / tail;
        }
    }

    @Patch(Target.class)
    static class Recover {
        static int run(int x, int divisor, int tail, int[] audit) {
            try {
                return match(Math.abs(x) / divisor) / tail;
            } catch (ArithmeticException error) {
                return 5;
            }
        }
    }

    @Patch(Target.class)
    static class PassThrough {
        static int run(int x, int divisor, int tail, int[] audit) {
            try {
                return match(Math.absExact(x) / divisor) / tail;
            } catch (NullPointerException error) {
                return 7;
            }
        }
    }

    @Patch(Target.class)
    static class Cleanup {
        static int run(int x, int divisor, int tail, int[] audit) {
            try {
                return match(Math.absExact(x) / divisor) / tail;
            } finally {
                audit[0]++;
            }
        }
    }

    @Patch(Target.class)
    static class FailingCleanup {
        static int run(int x, int divisor, int tail, int[] audit) {
            try {
                return match(Math.absExact(x) / divisor);
            } finally {
                audit[0] = 50 / tail;
            }
        }
    }

    @Patch(Target.class)
    static class Nested {
        static int run(int x, int divisor, int tail, int[] audit) {
            int result;
            try {
                try {
                    result = match(Math.absExact(x) / divisor);
                } finally {
                    audit[0]++;
                }
                return result;
            } finally {
                audit[0] += 2;
            }
        }
    }

    @Patch(Target.class)
    static class RecoverOrThrow {
        static int run(int x, int divisor, int tail, int[] audit) {
            try {
                return match(Math.absExact(x) / divisor) + 1;
            } catch (ArithmeticException error) {
                return 50 / tail;
            }
        }
    }

    private static byte[] fixture(Consumer<CodeBuilder> body) {
        return ClassFile.of().build(ClassDesc.of(Target.class.getName()),
                builder -> builder.withMethodBody("run", RUN, ClassFile.ACC_STATIC, body));
    }

    private static byte[] partial(boolean protectDivision) {
        return fixture(code -> {
            var start = code.newBoundLabel();
            code.iload(0).invokestatic(MATH, "abs", ABS);
            var split = code.newBoundLabel();
            code.iload(1).idiv();
            var end = code.newBoundLabel();
            code.bipush(100).iadd().ireturn();
            var handler = code.newBoundLabel();
            code.pop().bipush(-11).ireturn();
            if (protectDivision) code.exceptionCatch(split, end, handler, ARITHMETIC);
            else code.exceptionCatch(start, split, handler, ARITHMETIC);
        });
    }

    private static byte[] split(boolean prefix) {
        return fixture(code -> {
            if (prefix) code.bipush(7);
            var start = code.newBoundLabel();
            code.iload(0).invokestatic(MATH, "absExact", ABS);
            var split = code.newBoundLabel();
            code.iload(1).idiv();
            var end = code.newBoundLabel();
            if (prefix) code.iadd();
            code.bipush(100).iadd().ireturn();
            var first = code.newBoundLabel();
            code.pop().bipush(-11).ireturn();
            var second = code.newBoundLabel();
            code.pop().bipush(-22).ireturn();
            code.exceptionCatch(start, split, first, ARITHMETIC);
            code.exceptionCatch(split, end, second, ARITHMETIC);
        });
    }

    private record Runner(MethodHandle method, int[] audit) {
        int run(int x, int divisor, int tail) throws Throwable {
            return (int) method.invokeExact(x, divisor, tail, audit);
        }
    }

    private static Runner load(byte[] data) throws Exception {
        var lookup = MethodHandles.lookup().defineHiddenClass(data, true);
        var type = MethodType.methodType(int.class, int.class, int.class, int.class, int[].class);
        return new Runner(lookup.findStatic(lookup.lookupClass(), "run", type), new int[1]);
    }

    private static Runner edit(byte[] input, Class<?> rule) throws Exception {
        return load(Weaver.apply(input, bytes(rule)));
    }

    @Test
    void addedDivisionInheritsOnlyTheFinalInstructionProtection() throws Throwable {
        var protectedTail = edit(partial(true), Plain.class);
        assertEquals(102, protectedTail.run(-24, 4, 3));
        assertEquals(-11, protectedTail.run(24, 0, 1));
        assertEquals(-11, protectedTail.run(24, 4, 0));
        var outside = edit(partial(false), Plain.class);
        assertEquals(102, outside.run(-24, 4, 3));
        assertThrows(ArithmeticException.class, () -> outside.run(24, 0, 1));
        assertThrows(ArithmeticException.class, () -> outside.run(24, 4, 0));
    }

    @Test
    void templateCatchesFirstAndResumesAtTheOriginalContinuation() throws Throwable {
        for (boolean protectedTail : new boolean[]{false, true}) {
            var patched = edit(partial(protectedTail), Recover.class);
            assertEquals(102, patched.run(-24, 4, 3));
            assertEquals(105, patched.run(24, 0, 1));
            assertEquals(105, patched.run(24, 4, 0));
        }
    }

    @Test
    void uncaughtFailuresKeepTheHandlerOfTheThrowingInstruction() throws Throwable {
        for (boolean prefix : new boolean[]{false, true}) {
            byte[] input = split(prefix);
            var original = load(input);
            assertEquals(-11, original.run(Integer.MIN_VALUE, 2, 1));
            assertEquals(-22, original.run(24, 0, 1));
            var patched = edit(input, PassThrough.class);
            assertEquals(prefix ? 109 : 102, patched.run(-24, 4, 3));
            assertEquals(-11, patched.run(Integer.MIN_VALUE, 2, 1));
            assertEquals(-22, patched.run(24, 0, 1));
            assertEquals(-22, patched.run(24, 4, 0));
        }
    }

    @Test
    void cleanupRunsOnceBeforeEachOriginalHandler() throws Throwable {
        var patched = edit(split(false), Cleanup.class);
        assertEquals(102, patched.run(-24, 4, 3));
        assertEquals(1, patched.audit[0]);
        assertEquals(-11, patched.run(Integer.MIN_VALUE, 2, 1));
        assertEquals(2, patched.audit[0]);
        assertEquals(-22, patched.run(24, 0, 1));
        assertEquals(3, patched.audit[0]);
        assertEquals(-22, patched.run(24, 4, 0));
        assertEquals(4, patched.audit[0]);
    }

    @Test
    void distinguishesAnOriginalFailureFromANewFailureDuringCleanup() throws Throwable {
        var patched = edit(split(true), FailingCleanup.class);
        assertEquals(-11, patched.run(Integer.MIN_VALUE, 2, 1));
        assertEquals(50, patched.audit[0]);
        assertEquals(-22, patched.run(Integer.MIN_VALUE, 2, 0));
        assertEquals(-22, patched.run(4, 2, 0));
    }

    @Test
    void nestedCleanupDoesNotRecursivelyExtendTheHandlerTable() throws Throwable {
        var patched = edit(split(false), Nested.class);
        assertEquals(102, patched.run(8, 4, 0));
        assertEquals(3, patched.audit[0]);
        assertEquals(-11, patched.run(Integer.MIN_VALUE, 1, 0));
        assertEquals(6, patched.audit[0]);
        assertEquals(-22, patched.run(8, 0, 0));
        assertEquals(9, patched.audit[0]);
    }

    @Test
    void newFailureInRecoveryUsesTheLastRangeAndPreservesTheLiveStack() throws Throwable {
        var patched = edit(split(true), RecoverOrThrow.class);
        assertEquals(114, patched.run(-24, 4, 0));
        assertEquals(132, patched.run(Integer.MIN_VALUE, 2, 2));
        assertEquals(132, patched.run(24, 0, 2));
        assertEquals(-22, patched.run(Integer.MIN_VALUE, 2, 0));
    }

    @Test
    void refusesAnExternalJumpIntoTheMatchedExpression() throws Throwable {
        byte[] input = fixture(code -> {
            var normal = code.newLabel();
            var join = code.newLabel();
            code.iload(0).ifne(normal).bipush(12).goto_(join);
            code.labelBinding(normal).iload(0).invokestatic(MATH, "abs", ABS);
            code.labelBinding(join).iload(1).idiv().ireturn();
        });
        assertEquals(3, load(input).run(0, 4, 1));
        assertEquals(6, load(input).run(-24, 4, 1));
        assertThrows(IllegalArgumentException.class, () -> edit(input, Plain.class));
        assertThrows(IllegalArgumentException.class, () -> edit(input, Recover.class));
    }

    @Patch(Target.class)
    static class Guard {
        static void run(int x, int divisor, int tail, int[] audit) {
            when(x >= 1, x >= 2);
        }
    }

    @Test
    void refusesToMoveAComparisonAcrossAProtectionBoundary() throws Throwable {
        byte[] input = fixture(code -> {
            var no = code.newLabel();
            code.iload(0);
            var start = code.newBoundLabel();
            code.iconst_1().if_icmplt(no);
            var end = code.newBoundLabel();
            code.iconst_1().ireturn().labelBinding(no).iconst_0().ireturn();
            var handler = code.newBoundLabel();
            code.pop().iconst_m1().ireturn().exceptionCatch(start, end, handler, ARITHMETIC);
        });
        assertEquals(1, load(input).run(1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> edit(input, Guard.class));
    }
}
