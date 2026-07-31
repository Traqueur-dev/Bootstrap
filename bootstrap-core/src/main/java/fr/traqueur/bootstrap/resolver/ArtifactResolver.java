package fr.traqueur.bootstrap.resolver;

import fr.traqueur.bootstrap.config.DependencyManifest.Repository;
import org.eclipse.aether.RepositorySystem;
import org.eclipse.aether.RepositorySystemSession.CloseableSession;
import org.eclipse.aether.supplier.RepositorySystemSupplier;
import org.eclipse.aether.supplier.SessionBuilderSupplier;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.collection.CollectRequest;
import org.eclipse.aether.graph.Dependency;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.resolution.ArtifactResult;
import org.eclipse.aether.resolution.DependencyRequest;
import org.eclipse.aether.resolution.DependencyResolutionException;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Resolves Maven dependencies using Apache Maven Resolver 2.x.
 * This class handles downloading artifacts <strong>and their full transitive closure</strong>.
 *
 * <p>The {@link RepositorySystem} is built from the {@link RepositorySystemSupplier} shipped by
 * {@code maven-resolver-supplier-mvn3} (the <em>Maven3-aware</em> variant) rather than the basic
 * {@code maven-resolver-supplier}: same class name, but this one wires the full Maven model builder, so
 * parent POMs and imported BOMs are read. Without it, dependencies whose version is managed by a BOM
 * (e.g. Jetty, Jackson) were silently dropped and only the first level resolved.</p>
 */
public class ArtifactResolver {

    private final RepositorySystem repositorySystem;
    private final Path localRepositoryPath;
    private final List<RemoteRepository> repositories;

    /**
     * Creates a new artifact resolver.
     *
     * @param localRepositoryPath the local cache directory for downloaded artifacts
     * @param repositories the list of remote Maven repositories to use
     */
    public ArtifactResolver(Path localRepositoryPath, List<Repository> repositories) {
        this.repositorySystem = new RepositorySystemSupplier().get();
        this.localRepositoryPath = localRepositoryPath;

        this.repositories = repositories.stream()
            .map(repo -> new RemoteRepository.Builder(repo.id(), "default", repo.url()).build())
            .collect(Collectors.toList());

        // Add Maven Central if no repositories specified.
        if (this.repositories.isEmpty()) {
            this.repositories.add(
                new RemoteRepository.Builder("central", "default", "https://repo.maven.apache.org/maven2/").build()
            );
        }
    }

    /**
     * Resolves a list of dependencies and returns the paths to their JAR files.
     * This includes the full transitive dependency closure.
     *
     * @param dependencyCoordinates the dependencies in format "groupId:artifactId:version"
     * @return the list of paths to resolved JAR files
     * @throws DependencyResolutionException if resolution fails
     */
    public List<Path> resolve(List<String> dependencyCoordinates) throws DependencyResolutionException {
        List<Dependency> dependencies = new ArrayList<>();
        for (String coords : dependencyCoordinates) {
            Artifact artifact = new DefaultArtifact(coords);
            dependencies.add(new Dependency(artifact, "compile"));
        }

        CollectRequest collectRequest = new CollectRequest();
        collectRequest.setDependencies(dependencies);
        collectRequest.setRepositories(repositories);

        DependencyRequest dependencyRequest = new DependencyRequest();
        dependencyRequest.setCollectRequest(collectRequest);

        // Resolver 2.x : on passe par SessionBuilderSupplier (et non createSessionBuilder() nu) pour
        // hériter des défauts Maven — surtout le DependencySelector qui exclut les scopes test/provided
        // et les deps optionnelles. Sans lui, la résolution transitive complète tenterait de tirer les
        // deps de test (testng, docker-java, xerces…) et échouerait. La session est Closeable.
        try (CloseableSession session = new SessionBuilderSupplier(repositorySystem).get()
                .withLocalRepositoryBaseDirectories(localRepositoryPath)
                .setTransferListener(new SimpleTransferListener())
                .build()) {

            List<ArtifactResult> results = repositorySystem
                .resolveDependencies(session, dependencyRequest)
                .getArtifactResults();

            return results.stream()
                .map(result -> result.getArtifact().getPath())
                .collect(Collectors.toList());
        }
    }
}
