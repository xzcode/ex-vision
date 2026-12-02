package io.exvision.common;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class SecretStore {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public SecretStore(String dataDir) throws Exception { this(dataDir, null); }

    @Autowired
    public SecretStore(@Value("${vision.data-dir:./data}") String dataDir, JdbcTemplate jdbc) throws Exception {
        Path directory = Path.of(dataDir).toAbsolutePath().normalize();
        PrivateFiles.directory(directory);
        Path keyFile = directory.resolve("camera-key");
        if (!Files.exists(keyFile)) {
            if (jdbc != null && hasEncryptedValues(jdbc))
                throw new IllegalStateException("The camera-key file is missing but encrypted credentials exist. Restore the matching installation key from backup; a replacement key will not be generated.");
            byte[] generated = new byte[32];
            random.nextBytes(generated);
            try { PrivateFiles.create(keyFile, generated); }
            catch (java.nio.file.FileAlreadyExistsException ignored) { /* Concurrent first startup. */ }
        }
        byte[] bytes = PrivateFiles.read(keyFile);
        if (bytes.length != 32) throw new IllegalStateException("Invalid camera-key; restore the installation key backup.");
        key = new SecretKeySpec(bytes, "AES");
    }

    private static boolean hasEncryptedValues(JdbcTemplate jdbc) {
        return Boolean.TRUE.equals(jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<Boolean>) connection -> {
            java.util.Set<String> tables=new java.util.HashSet<>();
            try(var rows=connection.getMetaData().getTables(null,null,"%",new String[]{"TABLE"})) {
                while(rows.next())tables.add(rows.getString("TABLE_NAME").toLowerCase(java.util.Locale.ROOT));
            }
            for(String[] entry:new String[][]{{"vision_camera","password_cipher"},{"vision_webhook","url_cipher"},{"vision_webhook","secret_cipher"},{"vision_gb_device","password_cipher"}}) {
                if(!tables.contains(entry[0]))continue;
                try(var statement=connection.createStatement();var values=statement.executeQuery("SELECT COUNT(*) FROM "+entry[0]+" WHERE "+entry[1]+"<>''")) {
                    if(values.next()&&values.getLong(1)>0)return true;
                }
            }
            return false;
        }));
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return "";
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
            byte[] ciphertext = cipher.doFinal(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return "v1." + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce) + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(ciphertext);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Could not encrypt camera credential"); }
    }

    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return "";
        try {
            String[] parts = stored.split("\\.");
            if (parts.length != 3 || !parts[0].equals("v1")) throw new GeneralSecurityException();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Base64.getUrlDecoder().decode(parts[1])));
            return new String(cipher.doFinal(Base64.getUrlDecoder().decode(parts[2])), java.nio.charset.StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("Camera credential cannot be decrypted; restore the matching installation key.");
        }
    }
}
