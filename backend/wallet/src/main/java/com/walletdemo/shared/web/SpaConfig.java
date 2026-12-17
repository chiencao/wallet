// nexxo-fp: ffd520e4
package com.walletdemo.shared.web;

import java.io.IOException;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Serves the wallet SPA (built by Vite into classpath:/static/wallet/). Unknown paths under /wallet/ fall back to
 * index.html so client-side routes like /wallet/admin/reconciliation work on reload.
 */
@Configuration
public class SpaConfig implements WebMvcConfigurer {

  private static final String LOCATION = "classpath:/static/wallet/";

  @Override
  public void addViewControllers(ViewControllerRegistry registry) {
    registry.addRedirectViewController("/", "/wallet/"); // the wallet's own origin: the app lives under /wallet/
    registry.addRedirectViewController("/wallet", "/wallet/");
    registry.addViewController("/wallet/").setViewName("forward:/wallet/index.html");
  }

  @Override
  public void addResourceHandlers(ResourceHandlerRegistry registry) {
    registry.addResourceHandler("/wallet/**")
        .addResourceLocations(LOCATION)
        .resourceChain(true)
        .addResolver(new PathResourceResolver() {
          @Override
          protected Resource getResource(String resourcePath, Resource location) throws IOException {
            Resource index = new ClassPathResource("static/wallet/index.html");
            if (resourcePath.isEmpty() || resourcePath.endsWith("/")) {
              return index.exists() ? index : null;
            }
            Resource requested = location.createRelative(resourcePath);
            if (requested.exists() && requested.isReadable()) {
              return requested;
            }
            if (resourcePath.startsWith("assets/")) {
              return null; // missing hashed asset: real 404
            }
            return index.exists() ? index : null;
          }
        });
  }
}
