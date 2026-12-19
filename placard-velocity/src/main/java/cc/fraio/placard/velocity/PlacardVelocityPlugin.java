package cc.fraio.placard.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.ProxyServer;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;

public final class PlacardVelocityPlugin {
    private static final String[] REPOSITORIES = {
        "https://repo.papermc.io/repository/maven-public/",
        "https://repo1.maven.org/maven2/",
    };
    private static final String[][] LIBRARIES = {
        {"org/jetbrains/kotlin/kotlin-stdlib/2.3.0/kotlin-stdlib-2.3.0.jar", "kotlin-stdlib-2.3.0.jar"},
        {"org/spongepowered/configurate-yaml/4.2.0/configurate-yaml-4.2.0.jar", "configurate-yaml-4.2.0.jar"},
        {"org/spongepowered/configurate-core/4.2.0/configurate-core-4.2.0.jar", "configurate-core-4.2.0.jar"},
        {"org/yaml/snakeyaml/2.2/snakeyaml-2.2.jar", "snakeyaml-2.2.jar"},
        {"io/leangen/geantyref/geantyref/1.3.16/geantyref-1.3.16.jar", "geantyref-1.3.16.jar"},
        {"net/kyori/option/1.1.0/option-1.1.0.jar", "option-1.1.0.jar"},
    };

    private final ProxyServer server;
    private final Logger logger;
    private final Path dataDir;

    @Inject
    public PlacardVelocityPlugin(ProxyServer server, Logger logger, @DataDirectory Path dataDir) {
        this.server = server;
        this.logger = logger;
        this.dataDir = dataDir;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
        try {
            loadLibraries();
        } catch (Exception err) {
            logger.error("Failed to download Placard Velocity runtime libraries.", err);
            return;
        }
        new PlacardVelocityBootstrap(this, server, logger, dataDir).start();
    }

    private void loadLibraries() throws IOException, InterruptedException {
        Path libsDir = dataDir.resolve("libs");
        Files.createDirectories(libsDir);
        HttpClient client = null;
        try {
            for (String[] lib : LIBRARIES) {
                Path target = libsDir.resolve(lib[1]);
                if (!Files.isRegularFile(target) || Files.size(target) == 0L) {
                    if (client == null) {
                        client = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(15))
                            .followRedirects(HttpClient.Redirect.NORMAL)
                            .build();
                        logger.info("Downloading Placard Velocity runtime libraries to {}...", libsDir);
                    }
                    downloadFromMirrors(client, lib[0], target);
                }
                server.getPluginManager().addToClasspath(this, target);
            }
        } finally {
            if (client != null) {
                client.close();
            }
        }
    }

    private static void downloadFromMirrors(HttpClient client, String relativePath, Path target) throws IOException, InterruptedException {
        IOException lastError = null;
        for (String repo : REPOSITORIES) {
            try {
                download(client, repo + relativePath, target);
                return;
            } catch (IOException err) {
                lastError = err;
            }
        }
        throw lastError != null ? lastError : new IOException("No repository available for " + relativePath);
    }

    private static void download(HttpClient client, String url, Path target) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(30))
            .GET()
            .build();
        HttpResponse<InputStream> resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream());
        Path tmp = target.resolveSibling(target.getFileName() + ".part");
        try (InputStream in = resp.body()) {
            if (resp.statusCode() != 200) {
                throw new IOException("HTTP " + resp.statusCode() + " downloading " + url);
            }
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException err) {
            Files.deleteIfExists(tmp);
            throw err;
        }
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ignored) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException err) {
            Files.deleteIfExists(tmp);
            throw err;
        }
    }
}
