package io.jflux.benchmarks;

import static io.jflux.api.Edit.match;
import static io.jflux.api.Edit.when;

import io.jflux.api.Patch;
import vendor.Batch;

@Patch(Batch.class)
final class BatchRules {
    static int run(int count, int limit, boolean enabled) {
        when(enabled && count > 0, enabled && count >= 2 && limit > 0);
        return match(Math.abs(limit)) + 3;
    }
}
