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
* [Development builds](https://ci.moonrise.gg/job/pearlwire/job/dev%252F4.0.0/lastSuccessfulBuild/)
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

## License

PearlWire is licensed under the [GNU GPLv3](LICENSE).

## Credits

PearlWire is a fork of Velocity. Thanks to its contributors for the original
codebase.
