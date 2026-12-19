package com.cyecize.ioc.handlers;

import com.cyecize.ioc.config.MagicConfiguration;

/**
 * Auto-discovered plugin SPI loaded via {@link java.util.ServiceLoader}
 * ({@code META-INF/services/com.cyecize.ioc.handlers.MagicPlugin}).
 */
@FunctionalInterface
public interface MagicPlugin {
    void configure(MagicConfiguration configuration);
}
