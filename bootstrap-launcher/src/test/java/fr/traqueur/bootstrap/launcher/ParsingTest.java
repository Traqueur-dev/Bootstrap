package fr.traqueur.bootstrap.launcher;

import fr.traqueur.bootstrap.api.BootstrapException;
import fr.traqueur.bootstrap.api.LockedArtifact;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParsingTest {

    private static final String SHA = "a".repeat(64);

    @Test
    void parsesLockWithClassifierAndComments() {
        DependencyLock lock = DependencyLock.parse("lock", List.of(
                "# comment",
                "",
                "format 1",
                "repo central https://repo.maven.apache.org/maven2/",
                "artifact net.dv8tion:JDA:jar:6.1.2 " + SHA,
                "artifact org.lwjgl:lwjgl:jar:natives-linux:3.3.3 " + SHA));

        assertEquals("central", lock.repositories().getFirst().id());
        LockedArtifact natives = lock.artifacts().get(1);
        assertEquals("natives-linux", natives.classifier());
        assertEquals("org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3-natives-linux.jar", natives.repositoryPath());
        assertEquals("org.lwjgl:lwjgl:jar:natives-linux:3.3.3", natives.coordinates());
    }

    @Test
    void versionRangeCharactersDoNotBreakParsing() {
        // The former regex parser stopped at the first ']' and silently dropped dependencies.
        BootstrapException.Manifest error = assertThrows(BootstrapException.Manifest.class, () ->
                DependencyLock.parse("lock", List.of("format 1",
                        "repo central https://repo.maven.apache.org/maven2/",
                        "artifact g:a:jar:[1.0,2.0] " + SHA)));
        assertEquals(3, error.line());
    }

    @Test
    void rejectsMissingFormatAndUnknownDirectives() {
        assertThrows(BootstrapException.Manifest.class, () -> DependencyLock.parse("lock", List.of()));
        assertThrows(BootstrapException.Manifest.class, () -> DependencyLock.parse("lock", List.of("format 2")));
        BootstrapException.Manifest error = assertThrows(BootstrapException.Manifest.class,
                () -> DependencyLock.parse("lock", List.of("format 1", "dependency g:a:1")));
        assertEquals(2, error.line());
    }

    @Test
    void rejectsInsecureRepositoriesAndCredentials() {
        assertThrows(BootstrapException.Manifest.class, () -> DependencyLock.parse("lock",
                List.of("format 1", "repo plain http://repo.example.org/")));
        assertThrows(BootstrapException.Manifest.class, () -> DependencyLock.parse("lock",
                List.of("format 1", "repo secret https://user:token@repo.example.org/")));
    }

    @Test
    void rejectsPathTraversalInCoordinates() {
        assertThrows(BootstrapException.Manifest.class, () -> DependencyLock.parse("lock", List.of("format 1",
                "repo central https://repo.maven.apache.org/maven2/",
                "artifact g:..:jar:1.0 " + SHA)));
        assertThrows(IllegalArgumentException.class, () -> LockedArtifact.parse("g/x:a:jar:1.0", SHA));
    }

    @Test
    void parsesJarIndexAndRejectsDuplicates() {
        JarIndex index = JarIndex.parse("index", List.of("format 1", "jar " + SHA + " a-1.0.jar"));
        assertEquals("a-1.0.jar", index.entries().getFirst().fileName());
        assertThrows(BootstrapException.Manifest.class, () -> JarIndex.parse("index",
                List.of("format 1", "jar " + SHA + " a.jar", "jar " + SHA + " a.jar")));
        assertThrows(BootstrapException.Manifest.class, () -> JarIndex.parse("index",
                List.of("format 1", "jar " + SHA + " ../evil.jar")));
        assertTrue(JarIndex.EMPTY.entries().isEmpty());
    }
}
