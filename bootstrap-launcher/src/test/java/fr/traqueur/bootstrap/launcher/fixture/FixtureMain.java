package fr.traqueur.bootstrap.launcher.fixture;

import java.net.URL;
import java.util.List;

/** Application main class packaged into the test jars. */
public final class FixtureMain {

    public static volatile List<String> receivedArgs;
    public static volatile URL dependencyResource;
    public static volatile ClassLoader contextLoader;

    private FixtureMain() {
    }

    public static void main(String[] args) {
        receivedArgs = List.of(args);
        contextLoader = Thread.currentThread().getContextClassLoader();
        dependencyResource = contextLoader.getResource("dependency.txt");
    }
}
