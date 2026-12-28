package io.jflux.core;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import org.junit.jupiter.api.Test;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;

import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.*;

class ConstructorTest {
    static final class Label {
        final String text;

        Label(String text) {
            this.text = text;
        }

        Label(boolean left, String a, String b) {
            this.text = (left ? a : b).strip();
        }
    }

    @Patch(Label.class)
    static class Trim {
        Trim(String text) {
            match(text).trim();
        }

        @Rule(incoming = true)
        Trim(boolean left, String a, String b) {
            match(b.strip()).concat("!");
        }
    }

    @Test
    void constructorStatementEditsTheStoredValue() throws Throwable {
        byte[] output = Weaver.apply(bytes(Label.class), bytes(Trim.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var type = lookup.lookupClass();
        var init = lookup.findConstructor(type, MethodType.methodType(void.class, String.class));
        var field = lookup.findGetter(type, "text", String.class);
        String input = "  JFlux  ";
        assertSame(input, new Label(input).text);
        assertEquals("JFlux", (String) field.invoke(init.invoke(input)));
        var choose = lookup.findConstructor(type,
                MethodType.methodType(void.class, boolean.class, String.class, String.class));
        assertEquals("a!", (String) field.invoke(choose.invoke(true, " a ", " b ")));
        assertEquals("b!", (String) field.invoke(choose.invoke(false, " a ", " b ")));
    }

    static class Parent {
        final int inherited;

        Parent(int value, int[] audit) {
            inherited = value;
            audit[0]++;
        }

        Parent(Parent nested, int value, int[] audit) {
            this(nested.inherited + value, audit);
        }

        int adjusted(int x) { return x; }
        int result() { return inherited; }
    }

    static final class Child extends Parent {
        final int value;

        Child(int raw, int[] audit) {
            super(Math.abs(raw), audit);
            value = Math.negateExact(raw);
            audit[1]++;
        }

        Child(long raw, int[] audit) {
            this(Math.toIntExact(raw), audit);
            audit[2]++;
        }

        Child(boolean flag, int[] audit) {
            super(0, audit);
            value = flag ? 1 : 2;
        }

        Child(String text, int[] audit) {
            super(new Parent(1, audit), Integer.parseInt(text), audit);
            value = 7;
        }

        @Override int adjusted(int x) { return 3 * x; }
        @Override int result() { return value; }
    }

    @Patch(Child.class)
    static class Rules {
        @Rule("<init>")
        int parentArgument(int raw, int[] audit) {
            return match(Math.abs(raw)) + 2;
        }

        @Rule("<init>")
        static int field(Child self, int raw, int[] audit) {
            return match(Math.negateExact(raw)) + self.adjusted(raw);
        }

        @Rule("<init>")
        int delegateArgument(long raw, int[] audit) {
            return match(Math.toIntExact(raw)) + 1;
        }

        Rules(boolean flag, int[] audit) {
            when(flag, !flag);
        }
    }

    @Patch(Child.class)
    static class GuardedField {
        @Rule("<init>")
        static int guard(Child self, int raw, int[] audit) {
            try {
                return match(Math.negateExact(raw));
            } catch (ArithmeticException ignored) {
                return self.adjusted(4);
            } finally {
                audit[2]++;
            }
        }
    }

    @Patch(Child.class)
    static class Premature {
        @Rule("<init>")
        static int readBeforeSuper(Child self, String text, int[] audit) {
            return match(Integer.parseInt(text)) + self.adjusted(1);
        }
    }

    @Patch(Child.class)
    static class UnsafeHandler {
        @Rule("<init>")
        int handleBeforeThis(long raw, int[] audit) {
            try {
                return match(Math.toIntExact(raw));
            } catch (ArithmeticException failure) {
                return 0;
            }
        }
    }

    @Patch(Child.class)
    static class DelegatingTemplate {
        DelegatingTemplate() {}

        DelegatingTemplate(boolean flag, int[] audit) {
            this();
            when(flag, !flag);
        }
    }

    private static MethodHandle constructor(Class<?> parameter) throws Exception {
        byte[] output = Weaver.apply(bytes(Child.class), bytes(Rules.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        return lookup.findConstructor(lookup.lookupClass(), MethodType.methodType(void.class, parameter, int[].class));
    }

    @Test
    void transformsSuperAndThisArgumentsWithoutRepeatingInitialization() throws Throwable {
        int[] audit = new int[3];
        Parent direct = (Parent) constructor(int.class).invoke(-4, audit);
        assertEquals(6, direct.inherited);
        assertEquals(-8, direct.result());
        assertArrayEquals(new int[]{1, 1, 0}, audit);
        Parent delegated = (Parent) constructor(long.class).invoke(5L, audit);
        assertEquals(8, delegated.inherited);
        assertEquals(12, delegated.result());
        assertArrayEquals(new int[]{2, 2, 1}, audit);
        assertThrows(ArithmeticException.class, () -> constructor(long.class).invoke(Long.MAX_VALUE, audit));
        assertArrayEquals(new int[]{2, 2, 1}, audit);
    }

    @Test
    void bindsConstructorTemplatesByParametersAndLeavesOtherOverloadsAlone() throws Throwable {
        int[] audit = new int[3];
        var flag = constructor(boolean.class);
        assertEquals(2, ((Parent) flag.invoke(true, audit)).result());
        assertEquals(1, ((Parent) flag.invoke(false, audit)).result());
        Parent untouched = (Parent) constructor(String.class).invoke("9", audit);
        assertEquals(10, untouched.inherited);
        assertEquals(7, untouched.result());
        assertArrayEquals(new int[]{4, 0, 0}, audit);
    }

    @Test
    void resumesFinalFieldStoreAfterRecoveringAnInitializedReceiver() throws Throwable {
        byte[] bytes = Weaver.apply(bytes(Child.class), bytes(GuardedField.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(bytes, true);
        var init = lookup.findConstructor(lookup.lookupClass(),
                MethodType.methodType(void.class, int.class, int[].class));
        int[] audit = new int[3];
        assertEquals(12, ((Parent) init.invoke(Integer.MIN_VALUE, audit)).result());
        assertEquals(5, ((Parent) init.invoke(-5, audit)).result());
        assertArrayEquals(new int[]{2, 2, 2}, audit);
    }

    @Test
    void rejectsEarlyReceiverUseEvenAfterAnotherInstanceOfTheParentWasCreated() {
        var failure = assertThrows(IllegalArgumentException.class,
                () -> Weaver.apply(bytes(Child.class), bytes(Premature.class)));
        assertTrue(failure.getMessage().contains("before super"), failure::getMessage);
    }

    @Test
    void rejectsHandlersBeforeDelegationAndExplicitConstructorChainsInTemplates() {
        for (var template : List.of(UnsafeHandler.class, DelegatingTemplate.class)) {
            assertThrows(IllegalArgumentException.class, () -> Weaver.apply(bytes(Child.class), bytes(template)));
        }
    }
}
