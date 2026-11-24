package ph.quickdish.api.catalog;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import ph.quickdish.api.common.storage.ObjectStorage;

/** Test double: records every call so tests can assert exactly what reached storage. */
class InMemoryObjectStorage implements ObjectStorage {
    record Stored(byte[] content, String contentType) {
    }

    private final Map<String, Stored> objects = new ConcurrentHashMap<>();
    private final List<String> deletedKeys = new CopyOnWriteArrayList<>();

    @Override
    public void put(String key, byte[] content, String contentType) {
        objects.put(key, new Stored(content.clone(), contentType));
    }

    @Override
    public Optional<InputStream> open(String key) {
        Stored stored = objects.get(key);
        return stored == null ? Optional.empty() : Optional.of(new ByteArrayInputStream(stored.content()));
    }

    @Override
    public void delete(String key) {
        objects.remove(key);
        deletedKeys.add(key);
    }

    Map<String, Stored> objects() {
        return Map.copyOf(objects);
    }

    List<String> deletedKeys() {
        return new ArrayList<>(deletedKeys);
    }

    void reset() {
        objects.clear();
        deletedKeys.clear();
    }
}
