package com.cyecize.ioc.config.configurations;

import com.cyecize.ioc.config.BaseSubConfiguration;
import com.cyecize.ioc.config.MagicConfiguration;
import com.cyecize.ioc.events.ServiceDetailsCreated;
import com.cyecize.ioc.handlers.ServiceRegistrar;
import com.cyecize.ioc.services.DirectoryResolverImpl;

import java.io.File;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class ScanningConfiguration extends BaseSubConfiguration {

    private final Set<Class<? extends Annotation>> customServiceAnnotations;

    private final Set<Class<? extends Annotation>> customBeanAnnotations;

    private final Map<Class<?>, Class<? extends Annotation>> additionalClasses;

    private final Set<ServiceDetailsCreated> serviceDetailsCreatedCallbacks;

    private final Map<Class<? extends Annotation>, Set<Class<? extends Annotation>>> annotationAliases;

    private final List<ServiceRegistrar> serviceRegistrars;

    private final Set<File> additionalScanDirectories;

    private boolean serviceLoaderPluginsEnabled;

    private ClassLoader classLoader;

    public ScanningConfiguration(MagicConfiguration parentConfig) {
        super(parentConfig);
        this.customServiceAnnotations = new HashSet<>();
        this.customBeanAnnotations = new HashSet<>();
        this.additionalClasses = new HashMap<>();
        this.serviceDetailsCreatedCallbacks = new LinkedHashSet<>();
        this.annotationAliases = new HashMap<>();
        this.serviceRegistrars = new ArrayList<>();
        this.additionalScanDirectories = new LinkedHashSet<>();
        this.serviceLoaderPluginsEnabled = true;
        this.classLoader = Thread.currentThread().getContextClassLoader();
    }

    public ScanningConfiguration addCustomServiceAnnotation(Class<? extends Annotation> annotation) {
        this.customServiceAnnotations.add(annotation);
        return this;
    }

    public ScanningConfiguration addCustomServiceAnnotations(Collection<Class<? extends Annotation>> annotations) {
        this.customServiceAnnotations.addAll(Set.copyOf(annotations));
        return this;
    }

    public ScanningConfiguration addCustomBeanAnnotation(Class<? extends Annotation> annotation) {
        this.customBeanAnnotations.add(annotation);
        return this;
    }

    public ScanningConfiguration addCustomBeanAnnotations(Collection<Class<? extends Annotation>> annotations) {
        this.customBeanAnnotations.addAll(Set.copyOf(annotations));
        return this;
    }

    public ScanningConfiguration addAdditionalClassesForScanning(Map<Class<?>, Class<? extends Annotation>> additionalClasses) {
        this.additionalClasses.putAll(additionalClasses);
        return this;
    }

    public ScanningConfiguration addServiceDetailsCreatedCallback(ServiceDetailsCreated serviceDetailsCreated) {
        this.serviceDetailsCreatedCallbacks.add(serviceDetailsCreated);
        return this;
    }

    public ScanningConfiguration addAnnotationAlias(Class<? extends Annotation> externalAnnotation,
                                                    Class<? extends Annotation> magicAnnotation) {
        this.annotationAliases.computeIfAbsent(externalAnnotation, k -> new LinkedHashSet<>()).add(magicAnnotation);
        return this;
    }

    public ScanningConfiguration addServiceRegistrar(ServiceRegistrar registrar) {
        this.serviceRegistrars.add(registrar);
        return this;
    }

    public ScanningConfiguration addAdditionalScanRoot(Class<?> anchorClass) {
        final String dir = new DirectoryResolverImpl().resolveDirectory(anchorClass).getDirectory();
        this.additionalScanDirectories.add(new File(dir));
        return this;
    }

    public ScanningConfiguration addAdditionalScanDirectory(File directory) {
        this.additionalScanDirectories.add(directory);
        return this;
    }

    public ScanningConfiguration enableServiceLoaderPlugins(boolean enabled) {
        this.serviceLoaderPluginsEnabled = enabled;
        return this;
    }

    public ScanningConfiguration setClassLoader(ClassLoader classLoader) {
        this.classLoader = classLoader;
        return this;
    }

    public Set<Class<? extends Annotation>> getCustomBeanAnnotations() {
        return this.customBeanAnnotations;
    }

    public Set<Class<? extends Annotation>> getCustomServiceAnnotations() {
        return this.customServiceAnnotations;
    }

    public Map<Class<?>, Class<? extends Annotation>> getAdditionalClasses() {
        return this.additionalClasses;
    }

    public Set<ServiceDetailsCreated> getServiceDetailsCreatedCallbacks() {
        return this.serviceDetailsCreatedCallbacks;
    }

    public Map<Class<? extends Annotation>, Set<Class<? extends Annotation>>> getAnnotationAliases() {
        return this.annotationAliases;
    }

    public List<ServiceRegistrar> getServiceRegistrars() {
        return this.serviceRegistrars;
    }

    public Set<File> getAdditionalScanDirectories() {
        return this.additionalScanDirectories;
    }

    public boolean isServiceLoaderPluginsEnabled() {
        return this.serviceLoaderPluginsEnabled;
    }

    public ClassLoader getClassLoader() {
        return this.classLoader;
    }
}
