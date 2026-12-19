package com.cyecize.ioc.handlers;

import com.cyecize.ioc.config.MagicConfiguration;

import java.util.Set;

/**
 * Extension SPI invoked after class scanning and before dependency resolution.
 * Supports programmatic bean registration (e.g. MapStruct mappers, WebSocket handlers, dynamic proxies).
 * Can be registered via {@link com.cyecize.ioc.config.configurations.ScanningConfiguration#addServiceRegistrar}
 * or imported via {@link com.cyecize.ioc.annotations.Import} / {@code @Enable*} meta-annotations.
 */
@FunctionalInterface
public interface ServiceRegistrar {
    void registerServices(Set<Class<?>> scannedClasses, ServiceRegistry registry, MagicConfiguration configuration);
}
