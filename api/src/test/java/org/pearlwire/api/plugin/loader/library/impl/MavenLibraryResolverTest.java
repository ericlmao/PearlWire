/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader.library.impl;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pearlwire.api.plugin.loader.library.LibraryLoadingException;

class MavenLibraryResolverTest {

  private final Map<String, byte[]> files = new ConcurrentHashMap<>();

  @TempDir
  Path librariesDirectory;

  private HttpServer server;

  @BeforeEach
  void startRepository() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext("/", exchange -> {
      byte[] file = files.get(exchange.getRequestURI().getPath());
      exchange.sendResponseHeaders(file == null ? 404 : 200, file == null ? -1 : file.length);
      if (file != null) {
        exchange.getResponseBody().write(file);
      }
      exchange.close();
    });
    server.start();
  }

  @AfterEach
  void stopRepository() {
    server.stop(0);
  }

  @Test
  void downloadsLibraryWithItsDependencies() throws Exception {
    addArtifact("library", """
        <dependencies><dependency>
          <groupId>test</groupId><artifactId>transitive</artifactId><version>1.0</version>
        </dependency></dependencies>""");
    addArtifact("transitive", "");

    List<Path> jars = resolve("test:library:1.0");

    assertEquals(List.of(
        librariesDirectory.resolve("test/library/1.0/library-1.0.jar"),
        librariesDirectory.resolve("test/transitive/1.0/transitive-1.0.jar")), jars);
    assertArrayEquals("jar of library".getBytes(StandardCharsets.UTF_8),
        Files.readAllBytes(jars.getFirst()));
  }

  @Test
  void usesDownloadedLibraryWithoutRepository() throws Exception {
    addArtifact("library", "");
    List<Path> downloaded = resolve("test:library:1.0");
    files.clear();

    assertEquals(downloaded, resolve("test:library:1.0"));
  }

  @Test
  void rejectsLibraryWithWrongChecksum() throws Exception {
    addArtifact("library", "");
    files.put("/test/library/1.0/library-1.0.jar", "tampered".getBytes(StandardCharsets.UTF_8));

    assertThrows(LibraryLoadingException.class, () -> resolve("test:library:1.0"));
  }

  @Test
  void usesMirrorForLibrariesOnMavenCentral() throws Exception {
    addArtifact("library", """
        <dependencies><dependency>
          <groupId>test</groupId><artifactId>transitive</artifactId><version>1.0</version>
        </dependency></dependencies>""");
    addArtifact("/central", "transitive", "");

    assertEquals(2, resolve("test:library:1.0").size());
  }

  @Test
  void replacesMavenCentralWithMirror() throws Exception {
    addArtifact("/central", "library", "");

    assertEquals(1, resolve("test:library:1.0", "https://repo1.maven.org/maven2").size());
  }

  @Test
  void rejectsMissingLibrary() {
    assertThrows(LibraryLoadingException.class, () -> resolve("test:missing:1.0"));
  }

  @Test
  void defaultMirrorIsNotMavenCentral() {
    assertTrue(!MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR.contains("maven.org")
        && !MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR.contains("maven.apache.org"));
  }

  private List<Path> resolve(String coordinates) {
    return resolve(coordinates, serverUrl());
  }

  private List<Path> resolve(String coordinates, String repositoryUrl) {
    MavenLibraryResolver resolver =
        new MavenLibraryResolver(librariesDirectory, serverUrl() + "/central");
    resolver.addRepository(
        new RemoteRepository.Builder("test", "default", repositoryUrl).build());
    resolver.addDependency(new Dependency(new DefaultArtifact(coordinates), null));

    List<Path> jars = new ArrayList<>();
    resolver.register(jars::add);
    return jars;
  }

  private String serverUrl() {
    return "http://" + server.getAddress().getAddress().getHostAddress() + ":"
        + server.getAddress().getPort();
  }

  private void addArtifact(String name, String dependencies) throws NoSuchAlgorithmException {
    addArtifact("", name, dependencies);
  }

  private void addArtifact(String repository, String name, String dependencies)
      throws NoSuchAlgorithmException {
    String base = repository + "/test/" + name + "/1.0/" + name + "-1.0";
    addFile(base + ".pom", """
        <project>
          <modelVersion>4.0.0</modelVersion>
          <groupId>test</groupId><artifactId>%s</artifactId><version>1.0</version>
          %s
        </project>""".formatted(name, dependencies));
    addFile(base + ".jar", "jar of " + name);
  }

  private void addFile(String path, String content) throws NoSuchAlgorithmException {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    String checksum = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(bytes));
    files.put(path, bytes);
    files.put(path + ".sha1", checksum.getBytes(StandardCharsets.UTF_8));
  }
}
