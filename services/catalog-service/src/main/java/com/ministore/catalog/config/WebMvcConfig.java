package com.ministore.catalog.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

/**
 * Serves uploaded images at /media/**.
 *
 * Temporary by design: TASK-178 assigns static assets to NGINX as a transport
 * concern. Nothing stored changes when that happens — product_images.url holds a
 * relative path, so whoever serves /media/ can change without touching data.
 *
 * spring.web.resources.add-mappings is false in application.yml, which disables
 * Boot's DEFAULT handlers for /static and /public. An explicit handler registered
 * here is unaffected.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    private final StorageProperties properties;

    public WebMvcConfig(StorageProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(properties.mediaPath())
            .toAbsolutePath().normalize().toUri().toString();

        registry.addResourceHandler("/media/**")
            .addResourceLocations(location);
    }
}
