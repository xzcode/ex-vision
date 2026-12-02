package io.exvision.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import static org.assertj.core.api.Assertions.*;

class StorageMountSafetyTest {
    @TempDir Path temp;
    private JdbcTemplate db() { return new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:mount" + UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1", "sa", "")); }

    @Test void replacementMountpointNeverInheritsEnrollmentAcrossRestart() throws Exception {
        JdbcTemplate db = db();
        Path mount = Files.createDirectory(temp.resolve("nas"));
        String config = new ObjectMapper().writeValueAsString(java.util.List.of(java.util.Map.of("id", "nas", "path", mount.toString())));
        StorageService original = new StorageService(db, new ObjectMapper(), temp.resolve("unused").toString(), config);
        assertThat(original.writable(original.pools().getFirst())).isTrue();
        Files.writeString(mount.resolve("saved.mp4"), "recorded-video");
        Path detached = temp.resolve("detached-volume");
        Files.move(mount, detached);
        Files.createDirectory(mount); // Models the ordinary writable directory revealed by an unmount.
        assertThat(original.writable(original.pools().getFirst())).isFalse();
        assertThat(original.canRecord(original.pools().getFirst())).isFalse();
        StorageService restarted = new StorageService(db, new ObjectMapper(), temp.resolve("unused").toString(), config);
        assertThat(restarted.writable(restarted.pools().getFirst())).isFalse();
        assertThat(mount.resolve(".exvision-pool-nas")).doesNotExist();
        assertThatThrownBy(() -> restarted.trustedFile("nas", "saved.mp4")).isInstanceOf(java.io.IOException.class);
        Files.delete(mount); Files.move(detached, mount);
        assertThat(restarted.writable(restarted.pools().getFirst())).isTrue();
        assertThat(restarted.trustedFile("nas", "saved.mp4")).isEqualTo(mount.resolve("saved.mp4").toRealPath());
    }

    @Test void absentExplicitPoolIsNotCreatedAndCanRecoverWhenMounted() throws Exception {
        JdbcTemplate db = db(); Path absent = temp.resolve("absent-nas");
        String config = new ObjectMapper().writeValueAsString(java.util.List.of(java.util.Map.of("id", "nas", "path", absent.toString())));
        StorageService storage = new StorageService(db, new ObjectMapper(), temp.resolve("unused").toString(), config);
        assertThat(absent).doesNotExist();
        assertThat(storage.writable(storage.pools().getFirst())).isFalse();
        Files.createDirectory(absent);
        assertThat(storage.writable(storage.pools().getFirst())).isTrue();
        assertThat(db.queryForObject("SELECT COUNT(*) FROM vision_pool_identity", Integer.class)).isEqualTo(1);
    }

    @Test void changedFileStoreFailsClosed() throws Exception {
        JdbcTemplate db = db(); Path path = temp.resolve("local");
        StorageService storage = new StorageService(db, new ObjectMapper(), path.toString(), "");
        assertThat(storage.writable(storage.pools().getFirst())).isTrue();
        db.update("UPDATE vision_pool_identity SET store_fingerprint='different-volume'");
        StorageService restarted = new StorageService(db, new ObjectMapper(), path.toString(), "");
        assertThat(restarted.writable(restarted.pools().getFirst())).isFalse();
        assertThat(restarted.usable(restarted.pools().getFirst())).isZero();
        assertThat(Files.readString(path.resolve(".exvision-pool-default"))).hasSize(43);
    }
}
