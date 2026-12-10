package fr.traqueur.bootstrap.resolver;

import org.eclipse.aether.repository.Proxy;
import org.eclipse.aether.repository.ProxySelector;
import org.eclipse.aether.repository.RemoteRepository;

import java.net.InetSocketAddress;
import java.net.URI;

/**
 * Adapts a {@link java.net.ProxySelector} provided by a customizer to Maven Resolver.
 */
final class ProxySelectorAdapter implements ProxySelector {

    private final java.net.ProxySelector delegate;

    ProxySelectorAdapter(java.net.ProxySelector delegate) {
        this.delegate = delegate;
    }

    @Override
    public Proxy getProxy(RemoteRepository repository) {
        URI uri = URI.create(repository.getUrl());
        if (uri.getScheme() == null || uri.getScheme().equals("file")) {
            return null;
        }
        for (java.net.Proxy proxy : delegate.select(uri)) {
            if (proxy.type() == java.net.Proxy.Type.HTTP && proxy.address() instanceof InetSocketAddress address) {
                return new Proxy(uri.getScheme(), address.getHostString(), address.getPort());
            }
        }
        return null;
    }
}
