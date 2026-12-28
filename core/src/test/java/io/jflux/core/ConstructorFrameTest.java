package io.jflux.core;

import io.jflux.api.Patch;
import io.jflux.api.Rule;
import org.junit.jupiter.api.Test;

import java.lang.classfile.ClassFile;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static io.jflux.api.Edit.match;
import static io.jflux.core.WeaverTest.bytes;
import static java.lang.constant.ConstantDescs.*;
import static java.lang.constant.MethodTypeDesc.of;
import static org.junit.jupiter.api.Assertions.*;

class ConstructorFrameTest {
    static class Sample {}

    @Patch(Sample.class)
    static class Adjust {
        @Rule("<init>")
        int edit(int n) { return match(Math.abs(n)) + 1; }
    }

    private static byte[] original(boolean overwrite, int padding) {
        return ClassFile.of().build(Sample.class.describeConstable().orElseThrow(), builder ->
                builder.withMethodBody("<init>", of(CD_void, CD_int), ClassFile.ACC_PUBLIC, out -> {
                    out.aload(0).invokespecial(CD_Object, "<init>", of(CD_void));
                    if (overwrite) out.aconst_null().astore(0);
                    out.iload(1).invokestatic(Math.class.describeConstable().orElseThrow(), "abs", of(CD_int, CD_int)).pop();
                    for (int i = 0; i < padding; i++) out.nop();
                    out.return_();
                }));
    }

    @Test
    void usesAllAvailableSpaceForAValidConstructorEdit() throws Throwable {
        byte[] output = Weaver.apply(original(false, 65523), bytes(Adjust.class));
        var lookup = MethodHandles.lookup().defineHiddenClass(output, true);
        var init = lookup.findConstructor(lookup.lookupClass(), MethodType.methodType(void.class, int.class));
        assertNotNull(init.invoke(-5));
    }

    @Test
    void stillRejectsOverwrittenReceiver() {
        var error = assertThrows(IllegalArgumentException.class, () -> Weaver.apply(original(true, 0), bytes(Adjust.class)));
        assertTrue(error.getMessage().contains("initialization of this"), error::getMessage);
    }
}
