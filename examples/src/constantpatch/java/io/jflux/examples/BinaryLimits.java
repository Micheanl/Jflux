package io.jflux.examples;

import io.jflux.api.Inlined;
import io.jflux.api.Patch;
import vendor.Limits;

@Patch(Limits.class)
final class BinaryLimits {
    @Inlined({"#current", "client.Route#limit()I", "client.Route#choose@1"})
    static final int MAX = 12;

    @Inlined("client.Route#unit")
    static final String UNIT = "mi";
}
