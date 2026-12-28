package io.jflux.benchmarks.mixin;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.spongepowered.asm.service.IGlobalPropertyService;
import org.spongepowered.asm.service.IPropertyKey;

public final class Properties implements IGlobalPropertyService {
    private record Key(String name) implements IPropertyKey {}
    private final Map<IPropertyKey, Object> properties = new HashMap<>();

    public IPropertyKey resolveKey(String name) {
        return new Key(name);
    }

    public void setProperty(IPropertyKey key, Object value) {
        properties.put(key, value);
    }

    @SuppressWarnings("unchecked")
    public <T> T getProperty(IPropertyKey key) {
        return (T) properties.get(key);
    }

    public <T> T getProperty(IPropertyKey key, T fallback) {
        T value = getProperty(key);
        return value == null ? fallback : value;
    }

    public String getPropertyString(IPropertyKey key, String fallback) {
        return Objects.toString(properties.get(key), fallback);
    }
}
