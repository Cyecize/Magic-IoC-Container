package com.cyecize.ioc.services;

import com.cyecize.ioc.constants.Constants;
import com.cyecize.ioc.exceptions.ClassLocationException;

import java.io.File;
import java.io.IOException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * ClassLocator implementation for JAR files (try-with-resources, Multi-Release & JPMS safe).
 */
public class ClassLocatorForJarFile implements ClassLocator {

    @Override
    public Set<Class<?>> locateClasses(String directory) throws ClassLocationException {
        final Set<Class<?>> locatedClasses = new HashSet<>();
        final ClassLoader classLoader = Thread.currentThread().getContextClassLoader();

        try (JarFile jarFile = new JarFile(new File(directory))) {
            final Enumeration<JarEntry> entries = jarFile.entries();

            while (entries.hasMoreElements()) {
                final JarEntry jarEntry = entries.nextElement();
                final String entryName = jarEntry.getName();

                if (!entryName.endsWith(Constants.JAVA_BINARY_EXTENSION)
                        || entryName.startsWith("META-INF/")
                        || entryName.endsWith("module-info.class")
                        || entryName.endsWith("package-info.class")) {
                    continue;
                }

                final String className = entryName
                        .substring(0, entryName.length() - Constants.JAVA_BINARY_EXTENSION.length())
                        .replace('\\', '.')
                        .replace('/', '.');

                try {
                    locatedClasses.add(Class.forName(className, false, classLoader));
                } catch (ClassNotFoundException | LinkageError ignored) {
                    // Skip classes with missing optional compile-only dependencies
                }
            }
        } catch (IOException e) {
            throw new ClassLocationException(e.getMessage(), e);
        }

        return locatedClasses;
    }
}
