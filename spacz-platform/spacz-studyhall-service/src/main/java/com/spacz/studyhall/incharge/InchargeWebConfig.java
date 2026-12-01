package com.spacz.studyhall.incharge;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class InchargeWebConfig implements WebMvcConfigurer {

    private final InchargeAccessInterceptor inchargeAccessInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(inchargeAccessInterceptor).addPathPatterns("/api/**", "/amenities/**", "/images/**");
    }
}
