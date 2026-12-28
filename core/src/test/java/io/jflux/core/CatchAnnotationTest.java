package io.jflux.core;

import io.jflux.api.Patch;
import org.junit.jupiter.api.Test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeAnnotation;
import java.lang.classfile.attribute.CodeAttribute;
import java.util.List;

import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static org.junit.jupiter.api.Assertions.assertEquals;

class CatchAnnotationTest {
    @Target(ElementType.TYPE_USE)
    @Retention(RetentionPolicy.RUNTIME)
    @interface Visible {}

    @Target(ElementType.TYPE_USE)
    @Retention(RetentionPolicy.CLASS)
    @interface Invisible {}

    static class Sample {
        static int read(String input, int divisor, int[] audit) {
            try {
                int number = Integer.parseInt(input);
                Object value = input;
                return value instanceof @Visible @Invisible String ? number / divisor : -3;
            } catch (@Visible NumberFormatException e) {
                return -1;
            } catch (@Invisible ArithmeticException e) {
                return -2;
            }
        }
    }

    @Patch(Sample.class)
    static class Guarded {
        static int read(String input, int divisor, int[] audit) {
            try {
                return match(Integer.parseInt(input));
            } catch (NullPointerException | IndexOutOfBoundsException e) {
                return 5;
            } finally {
                audit[0]++;
            }
        }
    }

    @Test
    void insertedHandlersKeepVisibleAndInvisibleAnnotationsOnOriginalCatches() throws Exception {
        byte[] original = bytes(Sample.class);
        verify(original);
        verify(Weaver.apply(original, bytes(Guarded.class)));
    }

    private static void verify(byte[] bytes) {
        var method = ClassFile.of().parse(bytes).methods().stream()
                .filter(m -> m.methodName().equalsString("read")).findFirst().orElseThrow();
        var code = (CodeAttribute) method.code().orElseThrow();
        check(code, code.findAttribute(Attributes.runtimeVisibleTypeAnnotations()).orElseThrow().annotations(),
                NumberFormatException.class);
        check(code, code.findAttribute(Attributes.runtimeInvisibleTypeAnnotations()).orElseThrow().annotations(),
                ArithmeticException.class);
    }

    private static void check(CodeAttribute code, List<TypeAnnotation> annotations, Class<?> expected) {
        assertEquals(2, annotations.size());
        var target = annotations.stream().map(TypeAnnotation::targetInfo)
                .filter(TypeAnnotation.CatchTarget.class::isInstance).map(TypeAnnotation.CatchTarget.class::cast)
                .findFirst().orElseThrow();
        var handler = code.exceptionHandlers().get(target.exceptionTableIndex());
        assertEquals(expected.descriptorString(), handler.catchType().orElseThrow().asSymbol().descriptorString());
        var offset = annotations.stream().map(TypeAnnotation::targetInfo)
                .filter(TypeAnnotation.OffsetTarget.class::isInstance).map(TypeAnnotation.OffsetTarget.class::cast)
                .findFirst().orElseThrow();
        assertEquals(Opcode.INSTANCEOF.bytecode(), Byte.toUnsignedInt(code.codeArray()[code.labelToBci(offset.target())]));
    }
}
