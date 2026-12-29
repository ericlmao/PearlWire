/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.pearlwire.proxy.plugin.loader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.velocitypowered.api.plugin.InvalidPluginException;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.ap.PluginAnnotationProcessor;
import com.velocitypowered.api.plugin.ap.SerializedPluginDescription;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.proxy.VelocityServer;
import com.velocitypowered.proxy.command.VelocityCommandManager;
import com.velocitypowered.proxy.event.VelocityEventManager;
import com.velocitypowered.proxy.plugin.PluginClassLoader;
import com.velocitypowered.proxy.plugin.VelocityPluginManager;
import com.velocitypowered.proxy.plugin.loader.VelocityPluginContainer;
import com.velocitypowered.proxy.plugin.loader.java.JavaPluginLoader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;

/**
 * Compiles small plugins and loads them like the proxy does.
 */
class PluginLoaderTest {

  private static final String LIBRARY = """
      package library;
      public class Library {}
      """;

  private final List<PluginClassLoader> openLoaders = new ArrayList<>();

  @TempDir
  Path directory;

  private JavaPluginLoader pluginLoader;

  @BeforeEach
  void createPluginLoader() {
    pluginLoader = new JavaPluginLoader(Mockito.mock(ProxyServer.class), directory);
  }

  @AfterEach
  void closeLoaders() throws IOException {
    for (PluginClassLoader loader : openLoaders) {
      loader.close();
    }
  }

  @Test
  void processorWritesLoaderAndLibraries() throws Exception {
    Path jar = compile("described", """
        package described;
        import com.velocitypowered.api.plugin.Plugin;
        import org.pearlwire.api.plugin.loader.*;
        @Plugin(id = "described", loader = Main.Loader.class, libraries = {"a:b:1", "c:d:2"})
        public class Main {
          public static class Loader implements PluginLoader {
            public void classloader(PluginClasspathBuilder builder) {}
          }
        }
        """);
    JsonObject described = readDescription(jar);
    assertEquals("described.Main$Loader", described.get("loader").getAsString());
    assertEquals("[\"a:b:1\",\"c:d:2\"]", described.get("libraries").toString());

    assertNull(readDescription(compile("plain", plainPlugin("plain", ""))).get("loader"));
  }

  @Test
  void loaderAddsLibraryToPlugin() throws Exception {
    compile("library", LIBRARY);
    Class<?> main = load(compile("user", pluginWithLoader("user", "",
        "builder.addLibrary(new JarLibrary(%s));".formatted(path("library")))));

    Class<?> library = main.getClassLoader().loadClass("library.Library");
    assertEquals("user-libraries", library.getClassLoader().getName());
    assertNotNull(main.getClassLoader().getResource("library/Library.class"));
    assertEquals(1, Collections.list(
        main.getClassLoader().getResources("library/Library.class")).size());
  }

  @Test
  void jarOnPluginClasspathBelongsToPlugin() throws Exception {
    compile("library", LIBRARY);
    Class<?> main = load(compile("user", pluginWithLoader("user", "",
        "builder.addToPluginClasspath(%s);".formatted(path("library")))));
    Class<?> other = load(compile("other", plainPlugin("other", "")));

    Class<?> library = main.getClassLoader().loadClass("library.Library");
    assertEquals(main.getClassLoader(), library.getClassLoader());
    assertEquals(library, other.getClassLoader().loadClass("library.Library"));
  }

  @Test
  void onlyDependentsSeeLibraries() throws Exception {
    compile("library", LIBRARY);
    Class<?> owner = load(compile("owner", pluginWithLoader("owner", "",
        "builder.addLibrary(new JarLibrary(%s));".formatted(path("library")))));
    Class<?> direct = load(compile("direct", plainPlugin("direct", "owner")));
    Class<?> transitive = load(compile("transitive", plainPlugin("transitive", "direct")));
    Class<?> unrelated = load(compile("unrelated", plainPlugin("unrelated", "")));

    Class<?> library = owner.getClassLoader().loadClass("library.Library");
    assertEquals(library, direct.getClassLoader().loadClass("library.Library"));
    assertEquals(library, transitive.getClassLoader().loadClass("library.Library"));
    assertThrows(ClassNotFoundException.class,
        () -> unrelated.getClassLoader().loadClass("library.Library"));
  }

  @Test
  void providedAndOptionalDependenciesShareLibraries() throws Exception {
    compile("library", LIBRARY);
    Class<?> owner = load(compile("owner", pluginWithLoader("owner", "",
        "builder.addLibrary(new JarLibrary(%s));".formatted(path("library")))
        .replace("id = \"owner\"", "id = \"owner\", provides = \"alias\"")));
    Class<?> dependent = load(compile("dependent", plainPlugin("dependent", "alias")
        .replace("id = \"alias\"", "id = \"alias\", optional = true")));

    assertEquals(owner.getClassLoader().loadClass("library.Library"),
        dependent.getClassLoader().loadClass("library.Library"));
  }

  @Test
  void otherPluginsLoadAfterFailingLoader() throws Exception {
    compile("broken", pluginWithLoader("broken", "", "throw new IllegalStateException();"));
    compile("working", plainPlugin("working", ""));
    VelocityServer server = Mockito.mock(VelocityServer.class);
    VelocityPluginManager manager = new VelocityPluginManager(server);
    Mockito.when(server.getPluginManager()).thenReturn(manager);
    Mockito.when(server.getEventManager()).thenReturn(Mockito.mock(VelocityEventManager.class));
    Mockito.when(server.getCommandManager())
        .thenReturn(Mockito.mock(VelocityCommandManager.class));

    manager.loadPlugins(directory);

    assertFalse(manager.isLoaded("broken"));
    openLoaders.add(assertInstanceOf(PluginClassLoader.class, manager.getPlugin("working")
        .orElseThrow().getInstance().orElseThrow().getClass().getClassLoader()));
  }

  @Test
  void emptyLoaderMeansNone() {
    SerializedPluginDescription description = new Gson().fromJson(
        "{\"id\":\"empty\",\"main\":\"Main\",\"loader\":\"\"}",
        SerializedPluginDescription.class);

    assertNull(description.getLoader());
    assertEquals(List.of(), description.getLibraries());
  }

  @Test
  void processorRejectsUnknownLoader() {
    IllegalStateException error = assertThrows(IllegalStateException.class,
        () -> compile("unknown", """
            package unknown;
            @com.velocitypowered.api.plugin.Plugin(id = "unknown", loader = Missing.class)
            public class Main {}
            """));
    assertTrue(error.getMessage().contains("Can't find the plugin loader"), error.getMessage());
  }

  @Test
  void loaderGetsContextAndMayImplementLibraries() throws Exception {
    compile("library", LIBRARY);
    Class<?> main = load(compile("user", pluginWithLoader("user", "", """
        PluginProviderContext context = builder.getContext();
        if (!context.getDescription().getId().equals("user")
            || !context.getDataDirectory().endsWith("user")
            || !context.getPluginSource().endsWith("user.jar")) {
          throw new IllegalStateException("Wrong context");
        }
        builder.addLibrary(store -> new Object() {
          void add() {
            store.addLibrary(%s);
          }
        }.add());
        """.formatted(path("library")))));

    assertNotNull(main.getClassLoader().loadClass("library.Library"));
  }

  @Test
  void failingLoaderStopsPlugin() throws Exception {
    Path missing = compile("missing", pluginWithLoader("missing", "",
        "builder.addLibrary(new JarLibrary(java.nio.file.Path.of(\"missing.jar\")));"));
    assertThrows(RuntimeException.class, () -> load(missing));

    Path wrongType = compile("wrong", plainPlugin("wrong", ""));
    PluginDescription description = pluginLoader.loadCandidate(wrongType);
    PluginClasspathResolver resolver = new PluginClasspathResolver(directory);
    assertThrows(InvalidPluginException.class,
        () -> resolver.resolve(description, "wrong.Main", List.of()));
    assertThrows(InvalidPluginException.class,
        () -> resolver.resolve(description, "wrong.Missing", List.of()));
  }

  private Class<?> load(Path jar) throws Exception {
    PluginDescription description =
        pluginLoader.createPluginFromCandidate(pluginLoader.loadCandidate(jar));
    VelocityPluginContainer container = new VelocityPluginContainer(description);
    pluginLoader.createPlugin(container, pluginLoader.createModule(container));
    Class<?> main = container.getInstance().orElseThrow().getClass();
    openLoaders.add(assertInstanceOf(PluginClassLoader.class, main.getClassLoader()));
    return main;
  }

  private String path(String name) {
    return "java.nio.file.Path.of(\"%s\")".formatted(
        directory.resolve(name + ".jar").toString().replace("\\", "\\\\"));
  }

  private static String plainPlugin(String id, String dependency) {
    return """
        package %1$s;
        import com.velocitypowered.api.plugin.*;
        @Plugin(id = "%1$s", dependencies = {%2$s})
        public class Main {}
        """.formatted(id, dependencies(dependency));
  }

  private static String pluginWithLoader(String id, String dependency, String body) {
    return """
        package %1$s;
        import com.velocitypowered.api.plugin.*;
        import org.pearlwire.api.plugin.loader.*;
        import org.pearlwire.api.plugin.loader.library.impl.JarLibrary;
        @Plugin(id = "%1$s", dependencies = {%2$s}, loader = Loader.class)
        public class Main {}
        class Loader implements PluginLoader {
          private Loader() {}
          public void classloader(PluginClasspathBuilder builder) {
            %3$s
          }
        }
        """.formatted(id, dependencies(dependency), body);
  }

  private static String dependencies(String id) {
    return id.isEmpty() ? "" : "@Dependency(id = \"%s\")".formatted(id);
  }

  private static JsonObject readDescription(Path jar) throws IOException {
    try (JarFile file = new JarFile(jar.toFile());
        InputStream in = file.getInputStream(file.getEntry("velocity-plugin.json"))) {
      return JsonParser.parseString(new String(in.readAllBytes(), StandardCharsets.UTF_8))
          .getAsJsonObject();
    }
  }

  /**
   * Compiles a source file with the annotation processor and packs it into a jar.
   */
  private Path compile(String name, String source) throws IOException {
    Path work = Files.createDirectories(directory.resolve("work-" + name));
    Path classes = Files.createDirectories(work.resolve("classes"));
    String fileName = source.contains("class Library") ? "Library.java" : "Main.java";
    Path sourceFile = Files.writeString(work.resolve(fileName), source);

    JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
    StringWriter output = new StringWriter();
    try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, null)) {
      JavaCompiler.CompilationTask task = compiler.getTask(output, files, null,
          List.of("-classpath", System.getProperty("java.class.path"), "-d", classes.toString()),
          null, files.getJavaFileObjects(sourceFile));
      task.setProcessors(List.of(new PluginAnnotationProcessor()));
      if (!task.call()) {
        throw new IllegalStateException(output.toString());
      }
    }

    Path jar = directory.resolve(name + ".jar");
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar));
        Stream<Path> paths = Files.walk(classes)) {
      for (Path file : paths.filter(Files::isRegularFile).toList()) {
        out.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
        Files.copy(file, out);
        out.closeEntry();
      }
    }
    return jar;
  }
}
