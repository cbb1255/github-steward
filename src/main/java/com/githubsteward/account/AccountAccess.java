package com.githubsteward.account;

import com.githubsteward.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class AccountAccess implements WebMvcConfigurer, HandlerInterceptor {
    private final AccountController accounts;

    public AccountAccess(AccountController accounts) { this.accounts = accounts; }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/api/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        response.setHeader("Cache-Control", "no-store");
        if (handler instanceof HandlerMethod method && (method.getBeanType() == AccountController.class
                || method.getMethod().getName().equals("health"))) return true;
        var account = accounts.resolve(AccountController.token(request));
        if (account == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "LOGIN_REQUIRED", "请先登录");
        Owner.enter(account.id());
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        Owner.clear();
    }
}
