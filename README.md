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

## Plugin updates

To update a plugin, put the new JAR in `plugins/update` and restart the proxy. As
on Paper, it replaces the installed JAR before the plugins load. PearlWire
finds the plugin by its ID, so the file names can differ. The plugin then has the
file name of the new JAR, unless another file already has that name.

JARs of plugins that are not installed stay in the folder. To use another folder
or turn this off, edit `update-folder` in the `plugins` section of
`pearlwire.toml`.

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

Plugins can also make clients load a pack before they join a server, instead of
while they already play:

```java
@Subscribe
public void onConfiguration(PlayerConfigurationResourcePackEvent event) {
  event.setResourcePacks(this.pack);
}
```

The event runs on every server switch, but clients don't load a pack again that
they already have. Players join after a minute even if the pack is still loading,
or after 9 seconds with clients older than 1.20.5. This needs a client since 1.20.2.

To change which packs players keep, edit `resource-packs` in `pearlwire.toml` and run
`/velocity reload`. This file has all settings that are not part of Velocity.
After an update, PearlWire adds new settings to it with their default values and
keeps the rest of the file as it is.

## Flood limits

PearlWire disconnects players who send so many plugin messages or chat messages
that plugins can't keep up. It also limits how often ping passthrough pings each
server, and shares the answer between equal pings for a second. Change the limits
in the `flood-limits` section of `pearlwire.toml` if your mods need higher ones.

## Servers that stop responding

If a server stops responding, PearlWire moves its players to a fallback server
once `read-timeout` is over. Velocity disconnects them. To turn this off, set
`failover-on-unexpected-server-disconnect` to `false` in `velocity.toml`.

A server that doesn't respond while a player logs in to it has 6 seconds before
PearlWire tries the next one. Change `login-timeout` in the `server-connections`
section of `pearlwire.toml` if your servers need longer to let players in.

## Transfers on shutdown

With several proxies, players can move to another one when a proxy shuts down,
instead of being disconnected. Every proxy needs the same Redis settings as for
[shared queues](#server-queues), and the address where clients can reach it:

```toml
[shutdown-transfer]
enabled = true
address = "proxy-1.example.com:25565"
```

Also set `accepts-transfers = true` in `velocity.toml`, or the proxy won't
receive players. They go to the running proxy with the fewest players, where they
join like new players. Clients older than 1.20.5 are still disconnected, and so is
everyone if no other proxy is running.

The proxies trust the addresses in Redis, so anyone who can write to it can send
your players to their own server. Protect Redis with a password and a firewall.

Shutting down can take up to 10 seconds longer, so give the proxy enough time
before your service manager or container stops it.

## Forwarding modes

Servers can use a different player info forwarding mode than
`player-info-forwarding-mode` in `velocity.toml`. This helps if some of them don't
support modern forwarding:

```toml
[server-connections.forwarding-modes]
old-survival = "legacy"
```

All servers share the same forwarding secret. Anyone who can connect to a server
with the mode `legacy` or `none` without the proxy can join it as any player, so
block that with a firewall. PearlWire warns you about these servers if your other
servers are protected by the secret.

Clients older than 1.13 can't join servers that use `modern`. They can only join
the proxy if at least one server has a different mode. New modes apply to players
who connect to the server after `/velocity reload`.

## Server links

Clients since 1.21 can show links in their pause menu. Add yours to
`pearlwire.toml` and run `/velocity reload`:

```toml
[server-links.discord]
label = "<#5865f2>Discord"
url = "https://discord.gg/example"

[server-links.bugs]
type = "bug-report"
url = "https://example.com/bugs"
servers = ["survival"]
```

The comments in the file list all types. Without `servers`, players see the link
on every server.

If a server sends its own links, they are shown after yours. If a plugin on the
proxy sets the links of a player, the player only sees those until they switch
servers or the server sends links.

## Load balancing

PearlWire can spread players over several servers when they join the proxy. Add
the servers to `pearlwire.toml` and run `/velocity reload`:

```toml
[load-balancing]
servers = ["lobby-1", "lobby-2", "lobby-3"]
strategy = "LEAST_FULL"
```

| Strategy | Where players go |
| --- | --- |
| `LEAST_FULL` | The server with the smallest share of its slots in use |
| `RANDOM` | Any server, no matter how many players it has |

PearlWire pings the servers about every 2 seconds and only uses online ones.
If a player can't join the chosen server, it tries the others, then the `try`
list in `velocity.toml`. Players who join through a forced host still go to the
servers of that host. Plugins can choose another server in
`PlayerChooseInitialServerEvent`.

## Server queues

Players can wait for their turn to join a server with `/queue <server>`. They
stay in the queue while the server is full, offline or restarting, and
`/leavequeue` takes them out again. `/server` still connects players right away,
so deny `velocity.command.server` to players who should use the queue.

| Permission | Effect |
| --- | --- |
| `pearlwire.command.queue` | Use the queues. Everyone has it unless you deny it. |
| `pearlwire.queue.join.<queue>` | Join this queue. Everyone has it unless you deny it or turn on `require-permission`. |
| `pearlwire.queue.priority.<number>` | Go ahead of players with a lower number |
| `pearlwire.queue.priority.<queue>.<number>` | The same for one queue |
| `pearlwire.queue.full` | Be sent to full servers |
| `pearlwire.queue.full.<queue>` | The same for one queue |
| `pearlwire.command.queueadmin` | List, pause and resume queues, and add or remove players with `/queueadmin` |

The `queue` section of `pearlwire.toml` has the settings and messages. For
example, this adds `/kitpvp` and `/hub`, and shares the queues with all other
proxies that use the same Redis server:

```toml
[queue.commands]
kitpvp = "kitpvp"
hub = "lobby"

[queue.groups]
lobby = ["lobby-1", "lobby-2"]

[queue.redis]
enabled = true
host = "10.0.0.5"
password = "secret"
```

To keep the Redis credentials out of the file, set environment variables such as
`PEARLWIRE_QUEUE_REDIS_HOST`, `PEARLWIRE_QUEUE_REDIS_USERNAME` and
`PEARLWIRE_QUEUE_REDIS_PASSWORD`. Every setting in `[queue.redis]` has one, and it
has priority over the file unless it is empty. Restart the proxy after you change
them.

Run `/velocity reload` after you change the `queue` section. Players see new
commands in their suggestions after they switch servers.

To test the queues with Redis, set `PEARLWIRE_TEST_REDIS_PORT` to the port of a
local Redis server when you run the tests.

## Server notifier

Players with the permission `pearlwire.server-notifier` get a message when a
server goes offline or comes online. Nobody has the permission by default, so give
it to your staff. The proxy does not report the state that servers have when it
starts.

You can change the messages and how often the proxy checks the servers in the
`server-notifier` section of `pearlwire.toml`. Run `/velocity reload` afterwards:

```toml
[server-notifier]
check-interval = 5
failed-checks = 2

[server-notifier.messages]
online = "<green><server> is now online."
offline = "<red><server> has gone offline."
```

## License

PearlWire is licensed under the [GNU GPLv3](LICENSE).

## Credits

PearlWire is a fork of Velocity. Thanks to its contributors for the original
codebase.

The queues use [Jedis](https://github.com/redis/jedis), which is licensed under
the MIT license, to connect to Redis.

The flood limits, timeouts, forwarding modes, transfers on shutdown, server links
and resource packs during the configuration are adapted from
[Velocity-CTD](https://github.com/GemstoneGG/Velocity-CTD).

The plugin loaders are adapted from [Paper](https://github.com/PaperMC/Paper).
