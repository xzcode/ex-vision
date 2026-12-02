package io.exvision.recording;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class ProcessRunner {
    record Result(int exitCode, String output) {}
    private ProcessRunner() {}
    static Result run(List<String> command, Duration timeout) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        CompletableFuture<String> output = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[8192]; java.io.ByteArrayOutputStream kept = new java.io.ByteArrayOutputStream(); int count;
                while ((count = in.read(buffer)) != -1) if (kept.size() < 262144) kept.write(buffer, 0, Math.min(count, 262144 - kept.size()));
                output.complete(kept.toString(StandardCharsets.UTF_8));
            } catch (IOException e) { output.complete(""); }
        });
        try {
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly); process.destroyForcibly();
                throw new IOException("Media operation exceeded its time limit");
            }
            return new Result(process.exitValue(), output.get(5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            process.descendants().forEach(ProcessHandle::destroyForcibly); process.destroyForcibly(); Thread.currentThread().interrupt(); throw e;
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) { throw new IOException("Cannot read media tool result"); }
    }
}
