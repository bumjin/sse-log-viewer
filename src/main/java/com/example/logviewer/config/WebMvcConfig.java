package com.example.logviewer.config;

import com.example.logviewer.security.AuthInterceptor;
import com.example.logviewer.security.ContainerUserResolver;
import com.example.logviewer.security.UserResolver;
import com.example.logviewer.service.CommonAllowedPathPolicy;
import com.example.logviewer.service.ConnectionLimiter;
import com.example.logviewer.service.LogAccessPolicy;
import com.example.logviewer.service.LogService;
import com.example.logviewer.service.LogStreamService;
import com.example.logviewer.service.RegistryStore;
import com.example.logviewer.stream.LogFileStreamManager;
import com.example.logviewer.stream.StreamSettings;
import com.example.logviewer.util.SecurePathResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewResolverRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;

import java.nio.charset.StandardCharsets;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Spring MVC configuration and wiring.
 *
 * <p>To integrate another authentication system, replace the {@link #userResolver} bean.
 * To add per-user/role authorization, replace {@link #logAccessPolicy}.</p>
 */
@Configuration
@EnableWebMvc
@ComponentScan(basePackages = "com.example.logviewer.controller")
public class WebMvcConfig implements WebMvcConfigurer {

    @Bean
    public LogViewerProperties logViewerProperties() {
        return LogViewerProperties.load();
    }

    @Bean
    public SecurePathResolver securePathResolver(LogViewerProperties props) {
        List<String> bases = new ArrayList<>();
        if (props.isHomeEnabled()) {
            bases.add(System.getProperty("user.home"));
        }
        bases.addAll(props.getAllowedPaths());
        return new SecurePathResolver(bases);
    }

    @Bean
    public LogAccessPolicy logAccessPolicy(SecurePathResolver resolver) {
        return new CommonAllowedPathPolicy(resolver);
    }

    @Bean
    public RegistryStore registryStore(LogViewerProperties props) {
        String file = props.isRegistryEnabled() ? props.getRegistryFile() : null;
        return new RegistryStore(file == null ? null : Paths.get(file));
    }

    @Bean
    public LogService logService(LogViewerProperties props, SecurePathResolver resolver, LogAccessPolicy policy,
                                 RegistryStore registryStore) {
        return new LogService(props, resolver, policy, registryStore);
    }

    @Bean(initMethod = "start", destroyMethod = "shutdown")
    public LogFileStreamManager logFileStreamManager(LogViewerProperties props, SecurePathResolver resolver) {
        return new LogFileStreamManager(StreamSettings.from(props), resolver::resolve);
    }

    @Bean
    public ConnectionLimiter connectionLimiter(LogViewerProperties props) {
        return new ConnectionLimiter(props.getMaxConnectionsPerUser(), props.getMaxTotalConnections());
    }

    @Bean
    public LogStreamService logStreamService(LogService logService, LogFileStreamManager manager,
                                             ConnectionLimiter limiter, LogViewerProperties props) {
        return new LogStreamService(logService, manager, limiter, props);
    }

    @Bean
    public UserResolver userResolver(LogViewerProperties props) {
        return new ContainerUserResolver(props);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new AuthInterceptor(userResolver(logViewerProperties())))
                .addPathPatterns("/", "/api/**");
    }

    @Override
    public void configureViewResolvers(ViewResolverRegistry registry) {
        registry.jsp("/WEB-INF/views/", ".jsp");
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/resources/**").addResourceLocations("/resources/");
    }

    /**
     * Spring's default String converter writes ISO-8859-1 for text/* types, which would turn
     * Korean/UTF-8 log lines into '?' in the SSE stream. Force UTF-8.
     */
    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (int i = 0; i < converters.size(); i++) {
            if (converters.get(i) instanceof StringHttpMessageConverter) {
                converters.set(i, new StringHttpMessageConverter(StandardCharsets.UTF_8));
            }
        }
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setDefaultTimeout(0);
    }
}
