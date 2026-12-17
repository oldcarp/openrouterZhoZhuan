package com.openrouter.relay.refresh;

import com.openrouter.relay.model.ModelSnapshot;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 保存最近一次模型快照。内存缓存用于高频读取，
 * JSON 文件用于重启后恢复，避免服务重启后重新拉取上游目录。
 */
public class ModelSnapshotStore {

    private final Path storagePath;
    private Optional<ModelSnapshot> current = Optional.empty();

    public ModelSnapshotStore(Path storagePath) {
        this.storagePath = storagePath;
    }

    public void save(ModelSnapshot snapshot) {
        current = Optional.of(snapshot);
        persist(snapshot);
    }

    public Optional<ModelSnapshot> current() {
        return current.isPresent() ? current : load();
    }

    private void persist(ModelSnapshot snapshot) {
        try {
            if (storagePath.getParent() != null) {
                Files.createDirectories(storagePath.getParent());
            }
            Files.writeString(storagePath, ModelSnapshotCodec.toJson(snapshot));
        } catch (IOException exception) {
            // 快照缓存失效不应阻断模型刷新主流程。
        }
    }

    private Optional<ModelSnapshot> load() {
        if (!Files.exists(storagePath)) {
            return Optional.empty();
        }
        try {
            return Optional.of(ModelSnapshotCodec.fromJson(Files.readString(storagePath)));
        } catch (IOException exception) {
            return Optional.empty();
        }
    }
}
