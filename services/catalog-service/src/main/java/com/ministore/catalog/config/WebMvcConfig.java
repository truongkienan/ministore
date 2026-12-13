package com.ministore.catalog.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.time.Duration;

/**
 * Serves uploaded images at /media/**.
 *
 * NOT temporary, and this comment used to say it was. TASK-178 decided /media STAYS
 * here rather than moving to NGINX: nginx could serve it from disk only with the
 * media volume mounted into the web tier, which in Kubernetes needs ReadWriteMany
 * that the storage class does not offer — v5.4's own reversal trigger for object
 * storage was "catalog-service running more than one replica", the same constraint
 * seen from the other side — and it would give the write path and the read path
 * different owners across a shared mutable volume.
 *
 * product_images.url is still relative, so whoever serves /media/ can change
 * without touching data. That part was always true and is what keeps the decision
 * cheap to reverse.
 *
 * spring.web.resources.add-mappings is false in application.yml, which disables
 * Boot's DEFAULT handlers for /static and /public. An explicit handler registered
 * here is unaffected.
 */
@Configuration
public class WebMvcConfig implements WebMvcConfigurer {

    /**
     * A YEAR, IMMUTABLE — and the reason is that the URL cannot change meaning.
     *
     * ImageStorageService names every upload `UUID.randomUUID() + extension`, so a
     * /media/... URL is immutable BY CONSTRUCTION: replacing an image produces a new
     * UUID, never a new body at the old one. That is the exact precondition
     * `immutable` states, so a browser may skip even the conditional request.
     *
     * Without this the handler sent NO Cache-Control at all and every product image
     * revalidated on every page view — a 304 round trip per image, for ever.
     * TASK-178 found it by writing down why /media stays here.
     *
     * IT BELONGS AT THE SERVICE, NOT THE PROXY, BY TASK-178's OWN RULE: deciding
     * that a /media URL is immutable requires knowing that filenames are generated
     * UUIDs, which is application knowledge. nginx would have to be told; this
     * class already knows. It is also one place instead of three — both frontend
     * templates and the Ingress — and it is correct no matter which of them is in
     * front, including none.
     */
    private static final CacheControl MEDIA_CACHE =
        CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();

    private final StorageProperties properties;

    public WebMvcConfig(StorageProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(properties.mediaPath())
            .toAbsolutePath().normalize().toUri().toString();

        registry.addResourceHandler("/media/**")
            .addResourceLocations(location)
            .setCacheControl(MEDIA_CACHE);
    }
}
