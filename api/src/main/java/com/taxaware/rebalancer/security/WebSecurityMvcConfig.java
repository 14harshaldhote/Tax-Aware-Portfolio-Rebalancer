package com.taxaware.rebalancer.security;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebSecurityMvcConfig implements WebMvcConfigurer {

    private final PortfolioAccessInterceptor portfolioAccess;

    public WebSecurityMvcConfig(PortfolioAccessInterceptor portfolioAccess) {
        this.portfolioAccess = portfolioAccess;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(portfolioAccess).addPathPatterns("/api/v1/portfolios/**", "/api/v2/portfolios/**",
                "/api/v1/optimizations/**");
    }
}
