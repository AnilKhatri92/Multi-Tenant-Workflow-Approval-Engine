package com.flowforge.common;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Collections;
import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class IdempotencyInterceptor implements HandlerInterceptor, WebMvcConfigurer {
    public static final String HEADER = "Idempotency-Key";

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && method.hasMethodAnnotation(Required.class)) {
            var values = Collections.list(request.getHeaders(HEADER));
            if (values.size() != 1 || !values.getFirst().matches("[!-~&&[^,]]{1,255}")) {
                String detail = "Exactly one Idempotency-Key with 1–255 visible ASCII characters (excluding commas) is required";
                var exception = new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
                exception.getBody().setProperty("errors", Map.of(HEADER, detail));
                throw exception;
            }
        }
        return true;
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Required {}
}
