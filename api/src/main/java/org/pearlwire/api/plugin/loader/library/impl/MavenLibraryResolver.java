/*
 * Copyright (C) 2026 Velocity Contributors
 *
 * The Velocity API is licensed under the terms of the MIT License. For more details,
 * reference the LICENSE file in the api top-level directory.
 */

package org.pearlwire.api.plugin.loader.library.impl;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.apache.maven.repository.internal.MavenRepositorySystemUtils;
import org.checkerframework.checker.nullness.qual.Nullable;
import org.eclipse.aether.DefaultRepositorySystemSession;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.LocalRepository;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.repository.RepositoryPolicy;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.transfer.AbstractTransferListener;
import org.eclipse.aether.transfer.TransferEvent;
import org.eclipse.aether.transfer.TransferResource;
import org.pearlwire.api.plugin.loader.library.ClassPathLibrary;
import org.pearlwire.api.plugin.loader.library.LibraryLoadingException;
import org.pearlwire.api.plugin.loader.library.LibraryStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The maven library resolver acts as a resolver for yet to be resolved jar libraries that may be
 * pulled from a remote maven repository.
 *
 * <p>Plugins may create and configure a {@link MavenLibraryResolver} by creating a new one and
 * registering both a dependency artifact that should be resolved to a library at runtime and the
 * repository it is found in. An example of this would be the inclusion of the jooq library for
 * typesafe SQL queries:</p>
 *
 * <pre>{@code
 * MavenLibraryResolver resolver = new MavenLibraryResolver();
 * resolver.addDependency(new Dependency(new DefaultArtifact("org.jooq:jooq:3.17.7"), null));
 * resolver.addRepository(new RemoteRepository.Builder(
 *     "central", "default", MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR
 * ).build());
 * }</pre>
 *
 * <p>Plugins may register a {@link MavenLibraryResolver} after configuring it.</p>
 */
public class MavenLibraryResolver implements ClassPathLibrary {

  /**
   * The Maven Central mirror to download libraries from: Google's mirror, unless the server owner
   * names another one in the {@code PEARLWIRE_DEFAULT_CENTRAL_REPOSITORY} environment variable, or in
   * {@code PAPER_DEFAULT_CENTRAL_REPOSITORY}, which Paper reads.
   *
   * <p>Use this mirror or your own. The terms of Maven Central don't allow servers to download
   * libraries from it directly, and it limits the rate of those that do.</p>
   */
  public static final String MAVEN_CENTRAL_DEFAULT_MIRROR = findCentralMirror();

  private static final String GOOGLE_CENTRAL_MIRROR =
      "https://maven-central.storage-download.googleapis.com/maven2";
  private static final Set<String> MAVEN_CENTRAL_HOSTS =
      Set.of("repo1.maven.org", "repo.maven.apache.org");
  private static final Path LIBRARIES_DIRECTORY = Path.of("libraries");
  private static final Logger LOGGER = LoggerFactory.getLogger("MavenLibraryResolver");

  private final Path librariesDirectory;
  private final String centralMirror;
  private final List<RemoteRepository> repositories = new ArrayList<>();
  private final List<Dependency> dependencies = new ArrayList<>();

  /**
   * Creates a new maven library resolver instance.
   *
   * <p>The created instance will use the proxy's {@code libraries} folder to cache fetched libraries
   * in. Notably, the resolver is created without any repository, not even maven central. It is hence
   * crucial that plugins which aim to use this api register all required repositories before
   * submitting the {@link MavenLibraryResolver} to the
   * {@link org.pearlwire.api.plugin.loader.PluginClasspathBuilder}.</p>
   */
  public MavenLibraryResolver() {
    this(LIBRARIES_DIRECTORY, MAVEN_CENTRAL_DEFAULT_MIRROR);
  }

  MavenLibraryResolver(Path librariesDirectory, String centralMirror) {
    this.librariesDirectory = librariesDirectory;
    this.centralMirror = centralMirror;
  }

  /**
   * Adds the provided dependency to the library resolver. The artifact from the first valid
   * repository matching the passed dependency will be chosen.
   *
   * @param dependency the definition of the dependency the maven library resolver should resolve when
   *                   running
   * @see MavenLibraryResolver#addRepository(RemoteRepository)
   */
  public void addDependency(Dependency dependency) {
    this.dependencies.add(dependency);
  }

  /**
   * Adds the provided repository to the library resolver. The order in which these are added does
   * matter, as dependency resolving will start at the first added repository.
   *
   * <p>Maven Central is replaced with {@link #MAVEN_CENTRAL_DEFAULT_MIRROR}. This also applies to
   * libraries of other repositories that need libraries from Maven Central.</p>
   *
   * @param remoteRepository the configuration that defines the maven repository this library resolver
   *                         should fetch dependencies from
   */
  public void addRepository(RemoteRepository remoteRepository) {
    if (findMirror(remoteRepository) != null) {
      LOGGER.warn("A plugin uses Maven Central ({}), whose terms don't allow servers to download "
              + "libraries from it. Using {} instead. The plugin's author should use "
              + "MavenLibraryResolver.MAVEN_CENTRAL_DEFAULT_MIRROR.",
          remoteRepository.getUrl(), this.centralMirror, new Throwable("Repository added here"));
    }
    this.repositories.add(remoteRepository);
  }

  /**
   * Resolves the provided dependencies and adds them to the library store.
   *
   * @param store the library store the then resolved and downloaded dependencies are registered into
   * @throws LibraryLoadingException if resolving a dependency failed
   */
  @Override
  public void register(LibraryStore store) throws LibraryLoadingException {
    RepositorySystem system = new RepositorySystemSupplier().get();
    try {
      DefaultRepositorySystemSession session = createSession(system);
      CollectRequest libraries = new CollectRequest()
          .setDependencies(this.dependencies)
          .setRepositories(system.newResolutionRepositories(session, this.repositories));

      system.resolveDependencies(session, new DependencyRequest().setCollectRequest(libraries))
          .getArtifactResults().stream()
          .map(ArtifactResult::getArtifact)
          .forEach(library -> store.addLibrary(library.getFile().toPath()));
    } catch (DependencyResolutionException e) {
      throw new LibraryLoadingException("Could not download the libraries " + this.dependencies, e);
    } finally {
      system.shutdown();
    }
  }

  private DefaultRepositorySystemSession createSession(RepositorySystem system) {
    DefaultRepositorySystemSession session = MavenRepositorySystemUtils.newSession();
    // Profiles in the POMs of libraries can depend on properties such as java.version
    session.setSystemProperties(System.getProperties());
    session.setChecksumPolicy(RepositoryPolicy.CHECKSUM_POLICY_FAIL);
    session.setMirrorSelector(this::findMirror);
    session.setTransferListener(new DownloadLogger());

    LocalRepository localRepository = new LocalRepository(this.librariesDirectory.toFile());
    session.setLocalRepositoryManager(system.newLocalRepositoryManager(session, localRepository));
    return session;
  }

  /**
   * Finds the repository to use instead of Maven Central. Every POM has Maven Central as a
   * repository, so it can be used even if the plugin did not add it.
   *
   * @param repository the repository to check
   * @return the mirror, or {@code null} if the repository is not Maven Central
   */
  private @Nullable RemoteRepository findMirror(RemoteRepository repository) {
    if (!MAVEN_CENTRAL_HOSTS.contains(repository.getHost().toLowerCase(Locale.ROOT))
        || repository.getUrl().equals(this.centralMirror)) {
      return null;
    }
    return new RemoteRepository.Builder(repository)
        .setUrl(this.centralMirror)
        .setAuthentication(null)
        .setMirroredRepositories(List.of(repository))
        .build();
  }

  private static String findCentralMirror() {
    for (String variable : List.of("PEARLWIRE_DEFAULT_CENTRAL_REPOSITORY",
        "PAPER_DEFAULT_CENTRAL_REPOSITORY")) {
      String mirror = System.getenv(variable);
      if (mirror != null && !mirror.isBlank()) {
        return mirror;
      }
    }
    return GOOGLE_CENTRAL_MIRROR;
  }

  private static final class DownloadLogger extends AbstractTransferListener {

    @Override
    public void transferInitiated(TransferEvent event) {
      TransferResource file = event.getResource();
      LOGGER.info("Downloading {}{}", file.getRepositoryUrl(), file.getResourceName());
    }
  }
}
