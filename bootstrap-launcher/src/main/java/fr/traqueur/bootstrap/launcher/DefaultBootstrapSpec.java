package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapConfig;
import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.BootstrapListener;
import fr.traqueur.bootstrap.api.BootstrapSpec;
import fr.traqueur.bootstrap.api.Credentials;
import fr.traqueur.bootstrap.api.LaunchContext;
import fr.traqueur.bootstrap.api.Recovery;
import fr.traqueur.bootstrap.api.RepositorySpec;

import java.net.ProxySelector;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * {@link BootstrapSpec} backed by {@link Settings}.
 */
final class DefaultBootstrapSpec implements BootstrapSpec {

    private final Settings settings;
    private final List<BootstrapListener> listeners = new ArrayList<>();
    private final List<Consumer<LaunchContext>> beforeLaunch = new ArrayList<>();
    private Function<BootstrapException, Recovery> failureHandler = error -> new Recovery.Abort();

    DefaultBootstrapSpec(Settings settings) {
        this.settings = settings;
    }

    @Override
    public Path appDir() {
        return settings.appDir();
    }

    @Override
    public BootstrapConfig current() {
        return settings.toConfig();
    }

    @Override
    public BootstrapSpec cacheDir(Path directory) {
        settings.cacheDir(Objects.requireNonNull(directory, "directory"));
        return this;
    }

    @Override
    public BootstrapSpec offline(boolean offline) {
        settings.offline(offline);
        return this;
    }

    @Override
    public BootstrapSpec connectTimeout(Duration timeout) {
        settings.connectTimeout(Objects.requireNonNull(timeout, "timeout"));
        return this;
    }

    @Override
    public BootstrapSpec requestTimeout(Duration timeout) {
        settings.requestTimeout(Objects.requireNonNull(timeout, "timeout"));
        return this;
    }

    @Override
    public BootstrapSpec proxy(ProxySelector selector) {
        settings.proxy(Objects.requireNonNull(selector, "selector"));
        return this;
    }

    @Override
    public BootstrapSpec repositories(Consumer<RepositorySpec> configurer) {
        configurer.accept(new RepositorySpec() {
            @Override
            public RepositorySpec mirror(String repositoryId, URI url) {
                settings.mirror(Objects.requireNonNull(repositoryId, "repositoryId"), url);
                return this;
            }

            @Override
            public RepositorySpec credentials(String repositoryId, Credentials credentials) {
                settings.credentials(Objects.requireNonNull(repositoryId, "repositoryId"),
                        Objects.requireNonNull(credentials, "credentials"));
                return this;
            }
        });
        return this;
    }

    @Override
    public BootstrapSpec listener(BootstrapListener listener) {
        listeners.add(Objects.requireNonNull(listener, "listener"));
        return this;
    }

    @Override
    public BootstrapSpec beforeLaunch(Consumer<LaunchContext> hook) {
        beforeLaunch.add(Objects.requireNonNull(hook, "hook"));
        return this;
    }

    @Override
    public BootstrapSpec onFailure(Function<BootstrapException, Recovery> handler) {
        failureHandler = Objects.requireNonNull(handler, "handler");
        return this;
    }

    List<BootstrapListener> listeners() {
        return List.copyOf(listeners);
    }

    List<Consumer<LaunchContext>> beforeLaunchHooks() {
        return List.copyOf(beforeLaunch);
    }

    Recovery recover(BootstrapException error) {
        return Objects.requireNonNull(failureHandler.apply(error), "failure handler returned null");
    }
}
