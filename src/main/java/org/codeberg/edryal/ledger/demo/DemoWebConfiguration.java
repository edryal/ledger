package org.codeberg.edryal.ledger.demo;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Serves the dashboard from {@code src/main/resources/demo/}. Files in {@code static/} would be served with every
 * profile, so the page is kept outside it and mapped here, only with the {@code demo} profile.
 */
@Configuration
@Profile("demo")
class DemoWebConfiguration implements WebMvcConfigurer {

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/demo/**").addResourceLocations("classpath:/demo/");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        // Keeps the query, so /demo?autoplay starts the scenes.
        registry.addRedirectViewController("/demo", "/demo/index.html").setKeepQueryParams(true);
        registry.addRedirectViewController("/demo/live", "/demo/live/index.html");
    }
}
