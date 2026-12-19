package com.cyecize.ioc.services;

import com.cyecize.ioc.enums.DirectoryType;
import com.cyecize.ioc.models.Directory;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Paths;
import java.security.CodeSource;

/**
 * DirectoryResolver implementation using URI-to-Path conversion (preserves '+' and spaces safely).
 */
public class DirectoryResolverImpl implements DirectoryResolver {

    private static final String JAR_FILE_EXTENSION = ".jar";

    @Override
    public Directory resolveDirectory(Class<?> startupClass) {
        final String directory = this.getDirectory(startupClass);
        return new Directory(directory, this.getDirectoryType(directory));
    }

    @Override
    public Directory resolveDirectory(File directory) {
        try {
            final String path = directory.getCanonicalPath();
            return new Directory(path, this.getDirectoryType(path));
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    private String getDirectory(Class<?> cls) {
        final CodeSource codeSource = cls.getProtectionDomain().getCodeSource();
        if (codeSource == null || codeSource.getLocation() == null) {
            throw new IllegalStateException("Cannot resolve code source directory for class: " + cls.getName());
        }
        final URL location = codeSource.getLocation();
        try {
            return Paths.get(location.toURI()).toAbsolutePath().normalize().toString();
        } catch (URISyntaxException | IllegalArgumentException e) {
            return new File(location.getPath()).getAbsolutePath();
        }
    }

    private DirectoryType getDirectoryType(String directory) {
        final File file = new File(directory);
        if (!file.isDirectory() && directory.endsWith(JAR_FILE_EXTENSION)) {
            return DirectoryType.JAR_FILE;
        }
        return DirectoryType.DIRECTORY;
    }
}
