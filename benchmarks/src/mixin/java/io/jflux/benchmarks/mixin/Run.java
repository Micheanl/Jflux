package io.jflux.benchmarks.mixin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.service.MixinService;

public final class Run {
    public static void main(String[] args) throws IOException {
        byte[] input = Files.readAllBytes(Path.of(args[0]));
        MixinBootstrap.init();
        Mixins.addConfiguration("combat.mixins.json");
        LocalService service = (LocalService) MixinService.getService();
        byte[] output = service.transformer().transformClass(
                MixinEnvironment.getCurrentEnvironment(), "vendor.Combat", input);
        if (Arrays.equals(output, input)) {
            throw new IllegalStateException("Mixin did not transform vendor.Combat");
        }
        Path target = Path.of(args[1]);
        Files.createDirectories(target.toAbsolutePath().getParent());
        Files.write(target, output);
    }
}
