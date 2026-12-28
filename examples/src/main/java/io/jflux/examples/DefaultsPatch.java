package io.jflux.examples;

import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;

import io.jflux.api.Patch;
import vendor.Defaults;

@Patch(Defaults.class)
final class DefaultsPatch {
    static int limit = match(Math.abs(-7)) + 3;
    String label = match("  JFlux  ").trim();
    String title = match(Defaults.readLabel()).trim();

    static {
        when(limit > 8, limit > 10);
    }
}
