package io.exvision.common;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class SecretStoreTest {
    @TempDir Path directory;
    @Test
    void preservesInstallationKeyAndAuthenticatesCiphertext() throws Exception {
        SecretStore first = new SecretStore(directory.toString());
        String a = first.encrypt("credential-that-must-stay-private"), b = first.encrypt("credential-that-must-stay-private");
        assertThat(a).isNotEqualTo(b).doesNotContain("credential-that-must-stay-private");
        assertThat(new SecretStore(directory.toString()).decrypt(a)).isEqualTo("credential-that-must-stay-private");
        String[] parts = a.split("\\.");
        byte[] ciphertext = java.util.Base64.getUrlDecoder().decode(parts[2]);
        ciphertext[0] ^= 1;
        String changed = parts[0] + "." + parts[1] + "." + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ciphertext);
        assertThatThrownBy(() -> first.decrypt(changed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void missingKeyWithExistingEncryptedCredentialsNeverCreatesAReplacement() throws Exception {
        var db = new org.springframework.jdbc.core.JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:key" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("CREATE TABLE vision_camera(password_cipher VARCHAR(4096) NOT NULL)");
        db.update("INSERT INTO vision_camera(password_cipher) VALUES(?)", "v1.existing-encrypted-secret");
        assertThatThrownBy(() -> new SecretStore(directory.toString(), db)).isInstanceOf(IllegalStateException.class).hasMessageContaining("Restore the matching installation key");
        assertThat(directory.resolve("camera-key")).doesNotExist();
        db.update("DELETE FROM vision_camera");
        SecretStore cleanInstall = new SecretStore(directory.toString(), db);
        assertThat(cleanInstall.decrypt(cleanInstall.encrypt("new-installation"))).isEqualTo("new-installation");
    }
}
