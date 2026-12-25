package buildlogic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

@DisableCachingByDefault(because = "Resolve the latest GitHub release and verify its library on every build")
public abstract class FetchKrkrWgpu3Runtime extends DefaultTask {
    private static final String NAME = "libkrkrwgpu3.so";
    private static final String REPO = "SIRENA-Core/krkrwgpu3-android";
    private static final String LATEST = "https://github.com/" + REPO + "/releases/latest";
    private static final String RELEASES = "https://github.com/" + REPO + "/releases/download/";
    private static final String TAG_PATTERN = "native-arm64-[0-9a-f]{7}-[0-9]+";
    private static final Pattern TAG_LOCATION = Pattern.compile(
            "https://github\\.com/" + Pattern.quote(REPO) + "/releases/tag/(" + TAG_PATTERN + ")(?:[?#].*)?");
    private static final Pattern CHECKSUM_LINE =
            Pattern.compile("([0-9a-f]{64}) [ *]" + Pattern.quote(NAME));

    @Input public abstract Property<Boolean> getOffline();
    @OutputDirectory public abstract DirectoryProperty getJniDirectory();
    @OutputDirectory public abstract DirectoryProperty getGeneratedSourceDirectory();

    @TaskAction
    public void fetch() throws Exception {
        Path root = getJniDirectory().get().getAsFile().toPath();
        Files.createDirectories(root);
        Path dir = root.resolve("arm64-v8a");
        Files.createDirectories(dir);
        try (FileChannel channel = FileChannel.open(
                        root.resolve(".fetch.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                FileLock ignored = channel.lock()) {
            fetchLocked(root, dir);
        }
    }

    private void fetchLocked(Path root, Path dir) throws Exception {
        // Drop obsolete generated dependencies even on an offline cache hit.
        Files.deleteIfExists(dir.resolve("libSDL3.so"));
        Files.deleteIfExists(dir.resolve("libkrkrwgpu3_graphics_bridge.so"));
        try (var entries = Files.list(dir)) {
            entries.filter(path -> path.getFileName().toString().endsWith(".tmp"))
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // A concurrent download may own this temporary file.
                        }
                    });
        }

        Path target = dir.resolve(NAME);
        Path metadata = root.resolve("runtime.properties");
        String release;
        String expected;
        if (getOffline().get()) {
            if (!Files.isRegularFile(metadata)) {
                throw new GradleException("Offline krkrwgpu3 build has no resolved runtime metadata at "
                        + metadata + ". Run fetchKrkrWgpu3Runtime online first.");
            }
            Properties pins = readPins(metadata);
            release = pins.getProperty("release");
            expected = pins.getProperty(NAME);
            if (!Files.isRegularFile(target)) {
                throw new GradleException("Missing cached " + target + " for release " + release
                        + ". Run fetchKrkrWgpu3Runtime without --offline.");
            }
            String actual = digest(target);
            if (!actual.equals(expected)) {
                throw new GradleException("Cached " + NAME + " SHA-256 mismatch for " + release
                        + ": expected " + expected + ", got " + actual
                        + ". Run fetchKrkrWgpu3Runtime without --offline.");
            }
            getLogger().lifecycle("Reusing verified {} for release {} (offline)", target, release);
        } else {
            release = resolveLatestRelease();
            expected = fetchChecksum(release);
            if (Files.isRegularFile(target) && digest(target).equals(expected)) {
                getLogger().lifecycle("Reusing verified {} for latest release {}", target, release);
            } else {
                download(release, target, expected);
            }
        }

        writeIfChanged(metadata, "release=" + release + "\n" + NAME + "=" + expected + "\n");
        Path generatedSource = getGeneratedSourceDirectory().get().getAsFile().toPath()
                .resolve("com/core/nativeplugin/KrkrWgpu3RuntimeInfo.kt");
        writeIfChanged(generatedSource, "package com.core.nativeplugin\n\n"
                + "internal object KrkrWgpu3RuntimeInfo {\n"
                + "    const val SHA256: String = \"" + expected + "\"\n"
                + "}\n");
        getLogger().lifecycle("Resolved krkrwgpu3 runtime: {} (SHA-256 {})", release, expected);
    }

    private static Properties readPins(Path metadata) throws IOException {
        Properties pins = new Properties();
        try (Reader reader = Files.newBufferedReader(metadata, StandardCharsets.UTF_8)) {
            pins.load(reader);
        }
        String release = pins.getProperty("release", "");
        String expected = pins.getProperty(NAME, "");
        if (!pins.stringPropertyNames().equals(Set.of("release", NAME))
                || !release.matches(TAG_PATTERN)
                || !expected.matches("[0-9a-f]{64}")) {
            throw new GradleException("Invalid resolved krkrwgpu3 runtime metadata: " + metadata);
        }
        return pins;
    }

    private static String resolveLatestRelease() {
        HttpURLConnection connection = null;
        try {
            URL url = URI.create(LATEST).toURL();
            connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("User-Agent", "TyranorNext-build");
            int status = connection.getResponseCode();
            if (status < 300 || status >= 400) {
                throw new GradleException("Cannot resolve latest krkrwgpu3 release: "
                        + LATEST + " returned HTTP " + status);
            }
            String location = connection.getHeaderField("Location");
            if (location == null || location.isBlank()) {
                throw new GradleException("Cannot resolve latest krkrwgpu3 release: "
                        + LATEST + " redirected without a Location");
            }
            URI resolved = url.toURI().resolve(location.trim());
            Matcher matcher = TAG_LOCATION.matcher(resolved.toString());
            if (!matcher.matches()) {
                throw new GradleException("Unexpected latest krkrwgpu3 release location: " + resolved);
            }
            return matcher.group(1);
        } catch (IOException | URISyntaxException | IllegalArgumentException e) {
            throw new GradleException("Cannot resolve latest krkrwgpu3 release from " + LATEST
                    + ": " + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String fetchChecksum(String release) throws Exception {
        String url = RELEASES + release + "/SHA256SUMS";
        HttpURLConnection connection;
        try {
            connection = open(url);
        } catch (IOException e) {
            throw new GradleException("Cannot fetch " + url + ": " + e.getMessage(), e);
        }
        String text;
        try (InputStream in = connection.getInputStream()) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
        String digest = null;
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty()) {
                continue;
            }
            Matcher matcher = CHECKSUM_LINE.matcher(line);
            if (!matcher.matches() || digest != null) {
                throw new GradleException("Malformed SHA256SUMS for release " + release + ": " + url);
            }
            digest = matcher.group(1);
        }
        if (digest == null) {
            throw new GradleException("Empty SHA256SUMS for release " + release + ": " + url);
        }
        return digest;
    }

    private void download(String release, Path target, String expected) throws Exception {
        String url = RELEASES + release + "/" + NAME;
        getLogger().lifecycle("Downloading {} (latest release {})", url, release);
        Path temp = Files.createTempFile(target.getParent(), NAME, ".tmp");
        HttpURLConnection connection = null;
        try {
            connection = open(url);
            try (InputStream in = connection.getInputStream()) {
                Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
            }
            String actual = digest(temp);
            if (!actual.equals(expected)) {
                throw new GradleException(NAME + " SHA-256 mismatch for " + url + ": expected "
                        + expected + ", got " + actual);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new GradleException("Cannot fetch " + url + " to " + target + ": " + e.getMessage(), e);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
            Files.deleteIfExists(temp);
        }
    }

    private static HttpURLConnection open(String location) throws IOException {
        String current = location;
        for (int redirects = 0; redirects <= 5; redirects++) {
            URI uri;
            try {
                uri = URI.create(current);
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid URL: " + current, e);
            }
            if (!"https".equalsIgnoreCase(uri.getScheme())) {
                throw new IOException("Refusing non-HTTPS URL: " + current);
            }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(30000);
            connection.setReadTimeout(90000);
            connection.setRequestProperty("User-Agent", "TyranorNext-build");
            int status = connection.getResponseCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                String next = connection.getHeaderField("Location");
                connection.disconnect();
                if (next == null || next.isBlank()) {
                    throw new IOException("Redirect from " + current + " has no Location");
                }
                try {
                    current = uri.resolve(next.trim()).toString();
                } catch (IllegalArgumentException e) {
                    throw new IOException("Invalid redirect from " + current + ": " + next, e);
                }
                continue;
            }
            if (status != 200) {
                connection.disconnect();
                throw new IOException("HTTP " + status + " from " + current);
            }
            return connection;
        }
        throw new IOException("Too many redirects from " + location);
    }

    private static void writeIfChanged(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (Files.isRegularFile(file)
                && Files.size(file) == bytes.length
                && Arrays.equals(Files.readAllBytes(file), bytes)) {
            return;
        }
        Path temp = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, bytes);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static String digest(Path file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (var in = new DigestInputStream(Files.newInputStream(file), hash)) {
            in.transferTo(OutputStream.nullOutputStream());
        }
        return HexFormat.of().formatHex(hash.digest());
    }
}
