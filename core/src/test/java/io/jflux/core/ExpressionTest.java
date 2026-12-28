package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.local;
import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ExpressionTest {
    static class Target {
        static String name(String text, int end) { return text.substring(0, end); }
        static String name(String text) { return text; }
        static String first(List<String> values, int index) { return values.get(index); }
        static double sum(long units, double price, double extra) { return units * price - 1; }
        static long sum(long x, long y) { return x + y; }
        static long sum(long x, int y) { return x + y; }
        static int length(int[] input) { return input.length; }
        static int integer(int input) { return input; }
        static int slots(long a, double b, int x, int y) { return x - y; }
        static long zero() { return Long.MAX_VALUE - Math.abs(-3L); }
        static String append(String input, String suffix) { return input; }
        static double size(String input) {
            String text = input.trim();
            return text.length();
        }
    }

    @Patch(Target.class)
    static class Typed {
        static String name(String text, int end) { return match(text).trim(); }
        static String first(List<String> values, int index) { return match(values.get(index)).trim(); }
        static double sum(long units, double price, double extra) { return match(units * price) + extra; }
        static long sum(long x, long y) { return match(x + y) * 2; }
        static int length(int[] input) { return match(input.length) + 1; }
        static int slots(long a, double b, int x, int y) { return match(y) * 2; }
        static long zero() { return match(Math.abs(-3L)) + 1L; }
        static String append(String input, String suffix) { return match(input) + suffix; }
        static String size(String input) { return local(input.trim()).concat("!"); }
    }

    static class Duplicate {
        int pick(int x) { return x; }
        static int pick(Duplicate self, int x) { return x; }
    }

    @Patch(Duplicate.class)
    static class Collision {
        static int pick(Duplicate self, int x) { return match(x) + 1; }
    }

    @Test
    void rejectsAmbiguousStaticAndInstanceTargets() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> Weaver.apply(bytes(Duplicate.class), bytes(Collision.class)));
        assertTrue(error.getMessage().contains("Ambiguous target"), error::getMessage);
    }

    @Patch(Target.class)
    static class HiddenDependency {
        static class Helper {
            private static int inc(int value) { return value + 1; }
        }
        static int integer(int input) { return Helper.inc(match(input)); }
    }

    @Test
    void rejectsDependenciesOnClassesNestedInsideThePatch() {
        var error = assertThrows(IllegalArgumentException.class,
                () -> Weaver.apply(bytes(Target.class), bytes(HiddenDependency.class)));
        assertTrue(error.getMessage().contains("template"), error::getMessage);
    }

    @Test
    void preservesOverloadsAndEliminatesMarkers() throws Throwable {
        byte[] output = Weaver.apply(bytes(Target.class), bytes(Typed.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var type = lookup.lookupClass();
        var two = lookup.findStatic(type, "name", MethodType.methodType(String.class, String.class, int.class));
        var one = lookup.findStatic(type, "name", MethodType.methodType(String.class, String.class));
        String text = " ab ";
        assertEquals("a", (String) two.invokeExact(text, 1));
        assertSame(text, (String) one.invokeExact(text));
        var first = lookup.findStatic(type, "first", MethodType.methodType(String.class, List.class, int.class));
        assertEquals("ab", (String) first.invokeExact(List.of(text), 0));
        var price = lookup.findStatic(type, "sum", MethodType.methodType(double.class, long.class, double.class, double.class));
        assertEquals(11.5, (double) price.invokeExact(3L, 4.0, 0.5));
        var times = lookup.findStatic(type, "sum", MethodType.methodType(long.class, long.class, long.class));
        assertEquals(14L, (long) times.invokeExact(2L, 5L));
        var untouched = lookup.findStatic(type, "sum", MethodType.methodType(long.class, long.class, int.class));
        assertEquals(7L, (long) untouched.invokeExact(2L, 5));
        var length = lookup.findStatic(type, "length", MethodType.methodType(int.class, int[].class));
        assertEquals(4, (int) length.invokeExact(new int[3]));
        var slots = lookup.findStatic(type, "slots",
                MethodType.methodType(int.class, long.class, double.class, int.class, int.class));
        assertEquals(6, (int) slots.invokeExact(0L, 0d, 10, 2));
        var zero = lookup.findStatic(type, "zero", MethodType.methodType(long.class));
        assertEquals(Long.MAX_VALUE - 4, (long) zero.invokeExact());
        var append = lookup.findStatic(type, "append", MethodType.methodType(String.class, String.class, String.class));
        assertEquals("null.", (String) append.invokeExact((String) null, "."));
        var size = lookup.findStatic(type, "size", MethodType.methodType(double.class, String.class));
        assertEquals(3.0, (double) size.invokeExact(text));

        for (var method : ClassFile.of().parse(output).methods()) {
            int casts = 0;
            for (var op : method.code().orElseThrow()) {
                if (op instanceof InvokeInstruction call) {
                    assertFalse(call.owner().matches(Weaver.MARKERS));
                    assertFalse(call.name().equalsString("valueOf") && call.owner().asInternalName().equals("java/lang/Double"));
                }
                if (op instanceof java.lang.classfile.Instruction i && i.opcode() == Opcode.CHECKCAST) casts++;
            }
            assertEquals(method.methodName().equalsString("first") ? 1 : 0, casts);
        }
    }
}
