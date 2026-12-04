package com.example.logviewer.config;

import com.example.logviewer.security.SecurityHeadersFilter;
import org.springframework.web.servlet.support.AbstractAnnotationConfigDispatcherServletInitializer;

import javax.servlet.Filter;
import javax.servlet.ServletRegistration;

/**
 * Servlet 3.x bootstrap (no web.xml servlet declaration needed). Async support is enabled
 * on the dispatcher, which Server-Sent Events require.
 */
public class WebAppInitializer extends AbstractAnnotationConfigDispatcherServletInitializer {

    @Override
    protected Class<?>[] getRootConfigClasses() {
        return null;
    }

    @Override
    protected Class<?>[] getServletConfigClasses() {
        return new Class<?>[]{WebMvcConfig.class};
    }

    @Override
    protected String[] getServletMappings() {
        return new String[]{"/"};
    }

    @Override
    protected Filter[] getServletFilters() {
        return new Filter[]{new SecurityHeadersFilter()};
    }

    @Override
    protected void customizeRegistration(ServletRegistration.Dynamic registration) {
        registration.setAsyncSupported(true);
    }

    @Override
    protected javax.servlet.FilterRegistration.Dynamic registerServletFilter(
            javax.servlet.ServletContext servletContext, Filter filter) {
        javax.servlet.FilterRegistration.Dynamic reg = super.registerServletFilter(servletContext, filter);
        if (reg != null) {
            reg.setAsyncSupported(true);
        }
        return reg;
    }
}
