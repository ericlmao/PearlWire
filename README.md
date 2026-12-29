# PearlWire

PearlWire is a Minecraft proxy that lets players connect to multiple servers
through a single address.

## Why did you make PearlWire?

I wanted my proxy to do some extra stuff.

## Why not contribute to upstream?
Chances are they don't want it merged, but I still my stuff.

## Goals

* Keep the Java codebase easy to navigate and maintain.
* Handle thousands of players on a single proxy.
* Give plugin developers a flexible API.
* Support Paper, Sponge, Fabric and Forge.

## Downloads

* [Releases](https://github.com/ericlmao/PearlWire/releases) are the stable
  builds.
* [Development builds](https://ci.moonrise.gg/job/pearlwire/lastSuccessfulBuild/)
  are built from the latest commit that passed the tests. Use them to try a
  change before the next release.

## Building

Run `./gradlew build` from the repository root. The [Gradle](https://gradle.org)
wrapper builds PearlWire and runs the tests.

## Running

Download a build, or copy `PearlWire-<version>.jar` from `proxy/build/libs`,
into the directory where you want to run PearlWire. Run it with
`java -jar <filename>`, replacing `<filename>` with the JAR's name. PearlWire creates a default configuration
file on first launch.

## Plugin libraries

Plugins can have PearlWire download their libraries instead of bundling them.
List the Maven coordinates in `@Plugin`:

```java
@Plugin(id = "example", libraries = {"com.zaxxer:HikariCP:5.1.0"})
```

For other repositories or local JARs, write a plugin loader. It works like
[Paper's](https://docs.papermc.io/paper/dev/getting-started/paper-plugins/#loaders):

```java
@Plugin(id = "example", loader = ExampleLoader.class)
public class ExamplePlugin {}

public class ExampleLoader implements PluginLoader {
  @Override
  public void classloader(PluginClasspathBuilder classpathBuilder) {
    MavenLibraryResolver resolver = new MavenLibraryResolver();
    resolver.addRepository(new RemoteRepository.Builder(
        "example", "default", "https://repo.example.com/releases").build());
    resolver.addDependency(new Dependency(new DefaultArtifact("com.example:library:1.0"), null));
    classpathBuilder.addLibrary(resolver);
  }
}
```

These options are not part of Velocity's API. Run
`./gradlew :velocity-api:publishToMavenLocal` to install PearlWire's API, then
use it from `mavenLocal()` as `com.velocitypowered:velocity-api`.

A plugin and the plugins that depend on it can use its libraries. PearlWire
stores them in the `libraries` directory. It uses
Google's mirror instead of Maven Central. To use another mirror, set the
`PEARLWIRE_DEFAULT_CENTRAL_REPOSITORY` environment variable to its URL.

## Resource packs

Players keep their resource pack when they switch to a server that uses the same
one. PearlWire also recognizes the pack if both servers obfuscate it with
[Nexo](https://docs.nexomc.com/configuration/resourcepack), once a player has
joined each server through the proxy. This does not work for 1.20.2 clients,
which drop their packs on every switch. Plugins don't get a
`PlayerResourcePackStatusEvent` for a pack that the client keeps.

To change this, edit `resource-packs` in `pearlwire.toml` and run
`/velocity reload`. This file has all settings that are not part of Velocity.

## License

PearlWire is licensed under the [GNU GPLv3](LICENSE).

## Credits

PearlWire is a fork of Velocity. Thanks to its contributors for the original
codebase.

The plugin loaders are adapted from [Paper](https://github.com/PaperMC/Paper).
