package com.openrouter.relay.refresh;

import com.openrouter.relay.model.ModelSnapshot;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

public class ModelSnapshotStore {

    private final AtomicReference<ModelSnapshot> current = new AtomicReference<>();

    public void save(ModelSnapshot snapshot) {
        current.set(snapshot);
    }

    public Optional<ModelSnapshot> current() {
        return Optional.ofNullable(current.get());
    }
}
