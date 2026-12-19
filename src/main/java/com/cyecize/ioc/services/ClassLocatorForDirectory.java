package com.cyecize.ioc.services;

import com.cyecize.ioc.constants.Constants;
import com.cyecize.ioc.exceptions.ClassLocationException;

import java.io.File;
import java.util.HashSet;
import java.util.Set;

/**
 * ClassLocator implementation for directories (thread-safe, JPMS-safe).
 */
public class ClassLocatorForDirectory implements ClassLocator {
    private static final String INVALID_DIRECTORY_MSG = "Invalid directory '%s'.";

    @Override
    public Set<Class<?>> locateClasses(String directory) throws ClassLocationException {
        final File file = new File(directory);
        if (!file.isDirectory()) {
            throw new ClassLocationException(String.format(INVALID_DIRECTORY_MSG, directory));
        }

        final Set<Class<?>> locatedClasses = new HashSet<>();
        final ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        final File[] children = file.listFiles();
        if (children != null) {
            for (File innerFile : children) {
                this.scanDir(innerFile, "", classLoader, locatedClasses);
            }
        }
        return locatedClasses;
    }

    private void scanDir(File file, String packageName, ClassLoader classLoader, Set<Class<?>> locatedClasses) {
        if (file.isDirectory()) {
            if ("META-INF".equals(file.getName())) {
                return;
            }
            final String nextPackage = packageName + file.getName() + ".";
            final File[] children = file.listFiles();
            if (children != null) {
                for (File innerFile : children) {
                    this.scanDir(innerFile, nextPackage, classLoader, locatedClasses);
                }
            }
            return;
        }

        final String name = file.getName();
        if (!name.endsWith(Constants.JAVA_BINARY_EXTENSION)
                || "module-info.class".equals(name)
                || "package-info.class".equals(name)) {
            return;
        }

        final String className = packageName + name.substring(0, name.length() - Constants.JAVA_BINARY_EXTENSION.length());
        try {
            locatedClasses.add(Class.forName(className, false, classLoader));
        } catch (ClassNotFoundException | LinkageError ignored) {
            // Skip classes with missing optional dependencies during directory scan
        }
    }
}
