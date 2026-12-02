package io.exvision.common;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;

public final class PrivateFiles {
    private PrivateFiles() {}

    public static void directory(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Private directory must not be a symlink");
        Files.createDirectories(path);
        try { Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------")); }
        catch (UnsupportedOperationException ignored) { /* Windows ACLs are managed by installation. */ }
    }

    public static void create(Path path, byte[] data) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw new java.nio.file.FileAlreadyExistsException(path.toString());
        try {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException ignored) {
            Files.createFile(path);
        }
        Files.write(path, data, StandardOpenOption.WRITE);
    }

    public static byte[] read(Path path) throws IOException {
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Unsafe private file");
        return Files.readAllBytes(path);
    }
}
