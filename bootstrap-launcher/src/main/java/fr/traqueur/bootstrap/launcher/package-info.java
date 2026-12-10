/**
 * The launcher: the {@code Main-Class} of jars produced by the Bootstrap Gradle plugin.
 *
 * <p>Depends on the JDK and {@code bootstrap-api} only, because it is loaded by the JVM system class
 * loader and every class it pulls would be visible to the application.</p>
 */
package fr.traqueur.bootstrap.launcher;
