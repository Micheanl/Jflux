package io.jflux.examples;

import io.jflux.api.Patch;
import vendor.Limits;

@Patch(Limits.class)
final class NewLimits {
    static final int MAX = 12;
    static final String UNIT = "mi";
}
