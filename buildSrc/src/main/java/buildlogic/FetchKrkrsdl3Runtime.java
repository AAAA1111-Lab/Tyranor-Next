package buildlogic;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

@DisableCachingByDefault(because = "Verify local binaries against the pinned digests on every build")
public abstract class FetchKrkrsdl3Runtime extends DefaultTask {
    private static final String RELEASES =
            "https://github.com/SIRENA-Core/krsdl3-android/releases/download/";

    @InputFile
    @PathSensitive(PathSensitivity.NONE)
    public abstract RegularFileProperty getLockFile();

    @Input public abstract Property<Boolean> getOffline();
    @OutputDirectory public abstract DirectoryProperty getJniDirectory();

    @TaskAction
    public void fetch() throws Exception {
        Properties pins = new Properties();
        try (InputStream in = Files.newInputStream(getLockFile().get().getAsFile().toPath())) {
            pins.load(in);
        }
        Path dir = getJniDirectory().get().getAsFile().toPath().resolve("arm64-v8a");
        Files.createDirectories(dir);
        for (String name : List.of("libkrkrsdl3.so", "libSDL3.so")) {
            String expected = pins.getProperty(name);
            Path target = dir.resolve(name);
            if (Files.isRegularFile(target) && digest(target).equals(expected)) continue;
            String url = RELEASES + pins.getProperty("release") + "/" + name;
            if (getOffline().get()) {
                throw new GradleException("Missing or invalid " + target + ". Run fetchKrkrsdl3Runtime without --offline.");
            }
            getLogger().lifecycle("Downloading {}", url);
            Path temp = Files.createTempFile(dir, name, ".tmp");
            try {
                var connection = URI.create(url).toURL().openConnection();
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(90000);
                try (InputStream in = connection.getInputStream()) {
                    Files.copy(in, temp, StandardCopyOption.REPLACE_EXISTING);
                }
                String actual = digest(temp);
                if (!actual.equals(expected)) {
                    throw new GradleException(name + " SHA-256 mismatch: expected " + expected + ", got " + actual);
                }
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                throw new GradleException("Cannot fetch " + url + " to " + target, e);
            } finally {
                Files.deleteIfExists(temp);
            }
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
